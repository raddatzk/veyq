//! A Memory's or a chapter's media trash (ADR 0163 decisions 2 and 3; the web's *Trash* tab, Android's and Apple's
//! `MediaTrashSheet`), GNOME's way: an `AdwDialog` the header's ⋯ *Trash* opens (`win.memory-trash`), over core's
//! `MediaTrash` (`MediaTrash.*`, watched while the dialog is open). The trashed media newest deleted first as square
//! tiles on the core's grid, as the level's tiles ([crate::core_ui::tiles::framed]) — a photo's or a video's thumbnail
//! (`MediaTrash.Tile`, held while the dialog is open), a GPX track's or a music track's glyph with its name, a blocked
//! medium's sign —, each saying until which day it is kept (the server's window, `media_trash_until`) beside its check.
//! Activating a tile (a click, Enter, Space) selects it; a right click or a long press offers *Restore* and *Delete
//! forever* for that one; the action bar under the grid selects all or none, says how many are selected and restores or
//! deletes the selection forever. *Delete forever* is asked first in an `AdwAlertDialog` (the core's `purging` and its
//! question); what the core refused stands above the grid, one line per reason. Every state is the core's; the dialog
//! only lays it out.
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::rc::{Rc, Weak};

use adw::prelude::*;
use gtk::{gdk, gio, glib};

use crate::bridge::{self, Watch, wire::Answer, wire::Call, wire::MediaTrashKind, wire::MediaTrashShown, wire::TrashedMedium, wire::Update, wire::Watched};
use crate::core_ui::{said, words};

/// A tile's side in logical pixels until the core's grid framed it, and the edge its picture is held at (twice that).
const TILE: i32 = 128;

struct Inner {
    id: Cell<Option<i64>>,
    watch: RefCell<Option<Watch>>,
    dialog: adw::Dialog,
    body: gtk::Box,
    /// Under the grid: all or none, how many are selected, a write running, and the selection's Restore and Delete forever.
    bar: gtk::ActionBar,
    all: gtk::Button,
    count: gtk::Label,
    spinner: adw::Spinner,
    restore: gtk::Button,
    purge: gtk::Button,
    shown: RefCell<Option<MediaTrashShown>>,
    /// The decoded tiles by their blob id while the dialog is open, the ones being read, and the pictures waiting for them.
    tiles: RefCell<HashMap<String, gdk::Texture>>,
    reading: RefCell<HashSet<String>>,
    waiting: RefCell<HashMap<String, Vec<glib::WeakRef<gtk::Picture>>>>,
    /// *Delete forever*'s question while it shows, and whether it was asked for the core's current `purging`.
    asking: RefCell<Option<adw::AlertDialog>>,
    asked: Cell<bool>,
}

/// Opens the media trash of gallery [gallery] over [parent]; the core's trash closes with the dialog.
pub fn open(parent: &impl IsA<gtk::Widget>, gallery: i64) {
    let body = gtk::Box::new(gtk::Orientation::Vertical, 12);
    body.set_margin_top(12);
    body.set_margin_bottom(12);
    body.set_margin_start(12);
    body.set_margin_end(12);
    let clamp = adw::Clamp::builder().maximum_size(960).child(&body).build();
    let scroll = gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Never).vexpand(true).child(&clamp).build();
    let all = gtk::Button::builder().label(words::select_all()).build();
    let count = gtk::Label::builder().visible(false).build();
    count.add_css_class("dim-label");
    let spinner = adw::Spinner::builder().visible(false).build();
    let restore = gtk::Button::builder().label(words::trash_restore()).sensitive(false).build();
    restore.set_widget_name("media-trash-restore");
    let purge = gtk::Button::builder().label(words::trash_purge()).sensitive(false).build();
    purge.add_css_class("destructive-action");
    purge.set_widget_name("media-trash-purge");
    let bar = gtk::ActionBar::builder().revealed(false).build();
    bar.pack_start(&all);
    bar.pack_start(&count);
    bar.pack_end(&purge);
    bar.pack_end(&restore);
    bar.pack_end(&spinner);
    let view = adw::ToolbarView::new();
    view.add_top_bar(&adw::HeaderBar::new());
    view.set_content(Some(&scroll));
    view.add_bottom_bar(&bar);
    let dialog = adw::Dialog::builder().title(words::trash_title()).content_width(720).content_height(600).child(&view).build();
    dialog.set_widget_name("media-trash");
    let inner = Rc::new(Inner {
        id: Cell::new(None),
        watch: RefCell::new(None),
        dialog: dialog.clone(),
        body,
        bar,
        all,
        count,
        spinner,
        restore,
        purge,
        shown: RefCell::new(None),
        tiles: RefCell::new(HashMap::new()),
        reading: RefCell::new(HashSet::new()),
        waiting: RefCell::new(HashMap::new()),
        asking: RefCell::new(None),
        asked: Cell::new(false),
    });
    Inner::connect(&inner);
    let held = inner.clone();
    dialog.connect_closed(move |_| {
        held.watch.borrow_mut().take();
        if let Some(ask) = held.asking.borrow_mut().take() {
            ask.force_close();
        }
        if let Some(trash) = held.id.take() {
            bridge::send(Call::MediaTrashClose { trash });
        }
    });
    inner.draw();
    dialog.present(Some(parent));
    let weak = Rc::downgrade(&inner);
    glib::spawn_future_local(async move {
        let trash = match bridge::call(&Call::MediaTrashOpen { gallery }).await.map(|(a, _)| a) {
            Ok(Answer::TrashOpened { trash }) => trash,
            other => {
                eprintln!("veyq: the media trash did not open in the core: {other:?}");
                if let Some(inner) = weak.upgrade() {
                    inner.dialog.close();
                }
                return;
            }
        };
        let Some(inner) = weak.upgrade() else {
            bridge::send(Call::MediaTrashClose { trash });
            return;
        };
        inner.id.set(Some(trash));
        let Some((watch, updates)) = bridge::watch(&Watched::MediaTrash { trash }) else { return };
        *inner.watch.borrow_mut() = Some(watch);
        drop(inner);
        follow(weak, updates).await;
    });
}

async fn follow(weak: Weak<Inner>, updates: async_channel::Receiver<Result<Update, bridge::Unreadable>>) {
    while let Ok(update) = updates.recv().await {
        let Some(inner) = weak.upgrade() else { return };
        match update {
            Ok(Update::MediaTrash { shown, .. }) => {
                if let Some(s) = &shown {
                    eprintln!("veyq: media trash: {} rows, {} selected, busy {}, purging {}, said {}", s.rows.as_ref().map_or(-1, |r| r.len() as i64),
                        s.selected.len(), s.busy, s.purging.as_ref().map_or(0, Vec::len), s.said.iter().map(|n| n.msg.as_str()).collect::<Vec<_>>().join(","));
                }
                *inner.shown.borrow_mut() = shown;
                inner.draw();
            }
            Ok(_) => {}
            Err(e) => eprintln!("veyq: a media trash update did not read: {:?}", e.0),
        }
    }
}

impl Inner {
    /// The bar's buttons, each acting on the core's selection as the state shows it.
    fn connect(self: &Rc<Self>) {
        let w = Rc::downgrade(self);
        self.all.connect_clicked(move |_| {
            if let Some(trash) = w.upgrade().and_then(|i| i.id.get()) {
                bridge::send(Call::MediaTrashToggleAll { trash });
            }
        });
        let w = Rc::downgrade(self);
        self.restore.connect_clicked(move |_| {
            if let Some(i) = w.upgrade() {
                let selected = i.selected();
                i.restore(selected);
            }
        });
        let w = Rc::downgrade(self);
        self.purge.connect_clicked(move |_| {
            if let Some(i) = w.upgrade() {
                let selected = i.selected();
                i.ask_purge(selected);
            }
        });
    }

    fn selected(&self) -> Vec<String> {
        self.shown.borrow().as_ref().map(|s| s.selected.clone()).unwrap_or_default()
    }

    /// Restores [ids] (one tile's, or the selection): what the core refused arrives in its state's `said`.
    fn restore(&self, ids: Vec<String>) {
        let Some(trash) = self.id.get() else { return };
        if ids.is_empty() {
            return;
        }
        glib::spawn_future_local(async move {
            let answered = bridge::call(&Call::MediaTrashRestore { trash, media_ids: ids }).await.map(|(a, _)| a);
            eprintln!("veyq: media trash restore: {answered:?}");
        });
    }

    /// *Delete forever* of [ids] asked first: the core's `purging` and its question, drawn by [Inner::draw_purge].
    fn ask_purge(&self, ids: Vec<String>) {
        let Some(trash) = self.id.get() else { return };
        if !ids.is_empty() {
            bridge::send(Call::MediaTrashAskPurge { trash, media_ids: ids });
        }
    }

    fn draw(self: &Rc<Self>) {
        while let Some(child) = self.body.first_child() {
            self.body.remove(&child);
        }
        let shown = self.shown.borrow().clone();
        self.draw_purge(shown.as_ref());
        let status = |title: String| adw::StatusPage::builder().icon_name("user-trash-symbolic").title(title).vexpand(true).build();
        let spinner = || adw::StatusPage::builder().child(&adw::Spinner::builder().width_request(32).height_request(32).build()).vexpand(true).build();
        let Some(s) = shown else {
            self.bar.set_revealed(false);
            self.body.append(&spinner());
            return;
        };
        // what the last restore or purge refused, one line per reason (the core's `said`)
        for line in &s.said {
            let label = gtk::Label::builder().label(said::notice(line)).wrap(true).xalign(0.0).build();
            label.add_css_class("error");
            self.body.append(&label);
        }
        let rows = match s.rows.as_ref() {
            None if s.failed => {
                self.bar.set_revealed(false);
                self.body.append(&status(words::trash_load_failed()));
                return;
            }
            None => {
                self.bar.set_revealed(false);
                self.body.append(&spinner());
                return;
            }
            Some(rows) if rows.is_empty() => {
                self.bar.set_revealed(false);
                self.body.append(&status(words::trash_empty()));
                return;
            }
            Some(rows) => rows,
        };
        let hint = gtk::Label::builder().label(words::media_trash_hint()).wrap(true).xalign(0.0).build();
        hint.add_css_class("dim-label");
        self.body.append(&hint);
        let grid = gtk::FlowBox::builder()
            .selection_mode(gtk::SelectionMode::None)
            .homogeneous(true)
            .activate_on_single_click(true)
            .valign(gtk::Align::Start)
            .build();
        grid.update_property(&[gtk::accessible::Property::Label(&words::trash_title())]);
        let squares: Rc<RefCell<Vec<glib::WeakRef<gtk::Widget>>>> = Rc::default();
        for row in rows {
            let (child, square) = self.tile(row, s.selected.contains(&row.media_id), !s.busy);
            squares.borrow_mut().push(square.downgrade());
            grid.append(&child);
        }
        crate::core_ui::tiles::framed(&grid, squares);
        // activating a tile (a click, Enter, Space) selects it or no longer: its check shows which
        let w = Rc::downgrade(self);
        let ids: Vec<String> = rows.iter().map(|r| r.media_id.clone()).collect();
        grid.connect_child_activated(move |_, child| {
            let (Some(i), Some(id)) = (w.upgrade(), usize::try_from(child.index()).ok().and_then(|n| ids.get(n).cloned())) else { return };
            if let Some(trash) = i.id.get() {
                bridge::send(Call::MediaTrashToggle { trash, media_id: id });
            }
        });
        self.body.append(&grid);
        self.draw_bar(&s);
    }

    /// The bar under the grid as the state says: all or none, the count, a write running, the selection's two actions.
    fn draw_bar(&self, s: &MediaTrashShown) {
        self.bar.set_revealed(true);
        self.all.set_label(&if s.all_selected { words::select_none() } else { words::select_all() });
        self.all.set_sensitive(!s.busy);
        self.count.set_label(&said::notice(&s.selected_count));
        self.count.set_visible(!s.selected.is_empty());
        self.spinner.set_visible(s.busy);
        let picked = !s.selected.is_empty() && !s.busy;
        self.restore.set_sensitive(picked);
        self.purge.set_sensitive(picked);
    }

    /// One trashed medium: its thumbnail filling the square (a video's play badge on it), else its kind's glyph with its
    /// name; under it its check (the core's selection) and the day it is erased. Its menu offers *Restore* (where the core
    /// does) and *Delete forever* for this one.
    /// Answers the child and its square, whose side the core's grid sets.
    fn tile(self: &Rc<Self>, row: &TrashedMedium, selected: bool, enabled: bool) -> (gtk::FlowBoxChild, gtk::Widget) {
        let title = said::piece(&row.title);
        let square = gtk::Overlay::builder().height_request(TILE).build();
        square.set_overflow(gtk::Overflow::Hidden);
        square.add_css_class("card");
        match row.tile.as_ref().filter(|_| !row.blocked) {
            Some(blob) => {
                let picture = gtk::Picture::builder().content_fit(gtk::ContentFit::Cover).can_shrink(true).build();
                square.set_child(Some(&picture));
                self.show_tile(&picture, row, blob);
                if row.kind == MediaTrashKind::Video {
                    let badge = gtk::Image::builder().icon_name("media-playback-start-symbolic").pixel_size(16).halign(gtk::Align::Start).valign(gtk::Align::End)
                        .margin_start(6).margin_bottom(6).build();
                    badge.add_css_class("osd");
                    square.add_overlay(&badge);
                }
            }
            None => {
                let glyph = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(6).halign(gtk::Align::Center).valign(gtk::Align::Center)
                    .margin_start(8).margin_end(8).build();
                let image = gtk::Image::builder().icon_name(glyph_of(row)).pixel_size(32).build();
                image.add_css_class("dim-label");
                glyph.append(&image);
                // a medium without a picture says what it is called: its sealed name, else its kind's word (never "item N")
                if row.tile.is_none() {
                    let name = gtk::Label::builder().label(&title).wrap(true).wrap_mode(gtk::pango::WrapMode::WordChar).lines(2)
                        .ellipsize(gtk::pango::EllipsizeMode::End).justify(gtk::Justification::Center).max_width_chars(12).build();
                    name.add_css_class("caption");
                    glyph.append(&name);
                }
                square.set_child(Some(&gtk::Box::new(gtk::Orientation::Vertical, 0)));
                square.add_overlay(&glyph);
            }
        }
        // the check under the square, beside its day (GNOME floats no button over a view); the tile is the one toggle, as
        // the level's tiles are while the level picks
        let check = gtk::CheckButton::builder().active(selected).can_target(false).can_focus(false).build();
        let foot = gtk::Box::builder().spacing(4).build();
        foot.append(&check);
        if let Some(until) = &row.until_text {
            let line = gtk::Label::builder().label(words::media_trash_until(until)).ellipsize(gtk::pango::EllipsizeMode::End).xalign(0.0).hexpand(true).build();
            line.add_css_class("caption");
            line.add_css_class("dim-label");
            foot.append(&line);
        }
        let column = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(4).build();
        column.append(&square);
        column.append(&foot);
        let child = gtk::FlowBoxChild::builder().child(&column).sensitive(enabled).tooltip_text(&title).build();
        child.set_widget_name("media-trash-tile");
        child.update_property(&[gtk::accessible::Property::Label(&format!("{title}, {}", said::key(&row.kind_word)))]);
        child.update_state(&[gtk::accessible::State::Checked(if selected { gtk::AccessibleTristate::True } else { gtk::AccessibleTristate::False })]);
        self.tile_menu(&child, row);
        (child, square.upcast())
    }

    /// A tile's menu, a right click or a long press away: *Restore* where the core offers it, and *Delete forever*.
    fn tile_menu(self: &Rc<Self>, child: &gtk::FlowBoxChild, row: &TrashedMedium) {
        let actions = gio::SimpleActionGroup::new();
        let menu = gio::Menu::new();
        if row.restorable {
            let restore = gio::SimpleAction::new("restore", None);
            let (w, id) = (Rc::downgrade(self), row.media_id.clone());
            restore.connect_activate(move |_, _| {
                if let Some(i) = w.upgrade() {
                    i.restore(vec![id.clone()]);
                }
            });
            actions.add_action(&restore);
            menu.append(Some(&words::trash_restore()), Some("trashed.restore"));
        }
        let purge = gio::SimpleAction::new("purge", None);
        let (w, id) = (Rc::downgrade(self), row.media_id.clone());
        purge.connect_activate(move |_, _| {
            if let Some(i) = w.upgrade() {
                i.ask_purge(vec![id.clone()]);
            }
        });
        actions.add_action(&purge);
        menu.append(Some(&words::trash_purge()), Some("trashed.purge"));
        child.insert_action_group("trashed", Some(&actions));
        let popover = gtk::PopoverMenu::from_model(Some(&menu));
        popover.set_parent(child);
        popover.set_has_arrow(false);
        let open = {
            let popover = popover.downgrade();
            move |x: f64, y: f64| {
                if let Some(p) = popover.upgrade() {
                    p.set_pointing_to(Some(&gdk::Rectangle::new(x as i32, y as i32, 1, 1)));
                    p.popup();
                }
            }
        };
        let right = gtk::GestureClick::builder().button(gdk::BUTTON_SECONDARY).build();
        let on_right = open.clone();
        right.connect_pressed(move |g, _, x, y| {
            g.set_state(gtk::EventSequenceState::Claimed);
            on_right(x, y);
        });
        child.add_controller(right);
        let long = gtk::GestureLongPress::new();
        long.set_touch_only(true);
        long.connect_pressed(move |_, x, y| open(x, y));
        child.add_controller(long);
        // the popover is the tile's child: it goes with the tile
        child.connect_destroy(move |_| popover.unparent());
    }

    /// Shows tile [blob] of [row] in [picture]: held while the dialog is open, else read (`MediaTrash.Tile`) once for every
    /// picture that waits for it.
    fn show_tile(self: &Rc<Self>, picture: &gtk::Picture, row: &TrashedMedium, blob: &str) {
        if let Some(t) = self.tiles.borrow().get(blob) {
            picture.set_paintable(Some(t));
            return;
        }
        self.waiting.borrow_mut().entry(blob.to_owned()).or_default().push(picture.downgrade());
        if !self.reading.borrow_mut().insert(blob.to_owned()) {
            return;
        }
        let Some(trash) = self.id.get() else { return };
        let (weak, blob, media_id) = (Rc::downgrade(self), blob.to_owned(), row.media_id.clone());
        glib::spawn_future_local(async move {
            let answered = bridge::call(&Call::MediaTrashTile { trash, media_id }).await;
            let Some(inner) = weak.upgrade() else { return };
            inner.reading.borrow_mut().remove(&blob);
            let waiting = inner.waiting.borrow_mut().remove(&blob).unwrap_or_default();
            let texture = match answered {
                Ok((Answer::Bytes { .. }, Some(bytes))) => match gdk::Texture::from_bytes(&glib::Bytes::from_owned(bytes)) {
                    // its middle square, so the picture asks for a square at any width the grid gives it
                    Ok(t) => middle_square(&crate::core_ui::picture::within_edge(&t, TILE * 2)),
                    Err(e) => return eprintln!("veyq: a trashed tile did not decode: {e}"),
                },
                other => return eprintln!("veyq: MediaTrash.Tile answered {:?}", other.map(|(a, _)| a)),
            };
            inner.tiles.borrow_mut().insert(blob, texture.clone());
            for p in waiting.iter().filter_map(glib::WeakRef::upgrade) {
                p.set_paintable(Some(&texture));
            }
        });
    }

    /// *Delete forever*'s question while the core asks it (`purging`, `purgeQuestion`): Cancel, or Delete forever of the
    /// media the question named, handed back; gone with the asking.
    fn draw_purge(self: &Rc<Self>, shown: Option<&MediaTrashShown>) {
        let purging = shown.and_then(|s| s.purging.clone());
        let Some(ids) = purging else {
            self.asked.set(false);
            if let Some(ask) = self.asking.borrow_mut().take() {
                ask.force_close();
            }
            return;
        };
        let (Some(trash), false) = (self.id.get(), self.asked.get()) else { return };
        self.asked.set(true);
        let body = shown.and_then(|s| s.purge_question.as_ref()).map(said::notice).unwrap_or_default();
        let ask = adw::AlertDialog::builder().heading(words::trash_purge_confirm_title()).body(body).build();
        ask.add_responses(&[("cancel", &words::trash_cancel()), ("purge", &words::trash_purge())]);
        ask.set_response_appearance("purge", adw::ResponseAppearance::Destructive);
        ask.set_default_response(Some("cancel"));
        ask.set_close_response("cancel");
        let w = Rc::downgrade(self);
        ask.connect_response(None, move |_, response| {
            if let Some(i) = w.upgrade() {
                i.asking.borrow_mut().take();
            }
            if response == "purge" {
                let ids = ids.clone();
                glib::spawn_future_local(async move {
                    let answered = bridge::call(&Call::MediaTrashPurge { trash, media_ids: ids }).await.map(|(a, _)| a);
                    eprintln!("veyq: media trash purge: {answered:?}");
                });
            } else {
                bridge::send(Call::MediaTrashCancelPurge { trash });
            }
        });
        ask.present(Some(&self.dialog));
        *self.asking.borrow_mut() = Some(ask);
    }
}

/// The middle square of [texture] (its shorter side across), as the tile shows it: a picture's natural height follows its
/// width by its own aspect, so a square one fills the grid's square cell at any width.
fn middle_square(texture: &gdk::Texture) -> gdk::Texture {
    let (w, h) = (texture.width(), texture.height());
    let side = w.min(h);
    if side <= 0 || w == h {
        return texture.clone();
    }
    let mut downloader = gdk::TextureDownloader::new(texture);
    downloader.set_format(gdk::MemoryFormat::R8g8b8a8Premultiplied);
    let (whole, stride) = downloader.download_bytes();
    let (x, y, row) = (((w - side) / 2) as usize, ((h - side) / 2) as usize, side as usize * 4);
    let mut part = Vec::with_capacity(row * side as usize);
    for r in y..y + side as usize {
        let at = r * stride + x * 4;
        part.extend_from_slice(&whole[at..at + row]);
    }
    gdk::MemoryTexture::new(side, side, gdk::MemoryFormat::R8g8b8a8Premultiplied, &glib::Bytes::from_owned(part), row).upcast()
}

/// The glyph a tile without its picture shows: a blocked medium's sign, a track's place, a music track's note, else its
/// picture's kind.
fn glyph_of(row: &TrashedMedium) -> &'static str {
    if row.blocked {
        return "action-unavailable-symbolic";
    }
    match row.kind {
        MediaTrashKind::Track => "mark-location-symbolic",
        MediaTrashKind::Music => "audio-x-generic-symbolic",
        MediaTrashKind::Video => "video-x-generic-symbolic",
        MediaTrashKind::Photo => "image-x-generic-symbolic",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(kind: MediaTrashKind, blocked: bool) -> TrashedMedium {
        TrashedMedium {
            media_id: "m".into(),
            kind,
            title: crate::bridge::wire::Piece::Plain { text: "t".into() },
            kind_word: "media_kind_photo".into(),
            tile: None,
            aspect: 1.0,
            blocked,
            restorable: !blocked,
            deleted_text: None,
            until_text: None,
        }
    }

    #[test]
    fn a_tiles_picture_is_its_middle_square() {
        let pixels: Vec<u8> = (0..4 * 2).flat_map(|i| [i as u8, 0, 0, 255]).collect();
        let wide: gdk::Texture = gdk::MemoryTexture::new(4, 2, gdk::MemoryFormat::R8g8b8a8Premultiplied, &glib::Bytes::from_owned(pixels), 16).upcast();
        let square = middle_square(&wide);
        assert_eq!((square.width(), square.height()), (2, 2));
        let mut d = gdk::TextureDownloader::new(&square);
        d.set_format(gdk::MemoryFormat::R8g8b8a8Premultiplied);
        let (bytes, stride) = d.download_bytes();
        // the columns 1 and 2 of both rows: pixels 1, 2, 5, 6
        assert_eq!([bytes[0], bytes[4], bytes[stride], bytes[stride + 4]], [1, 2, 5, 6]);
    }

    #[test]
    fn a_medium_without_its_picture_shows_its_kinds_glyph_and_a_blocked_one_the_sign() {
        assert_eq!(glyph_of(&row(MediaTrashKind::Track, false)), "mark-location-symbolic");
        assert_eq!(glyph_of(&row(MediaTrashKind::Music, false)), "audio-x-generic-symbolic");
        assert_eq!(glyph_of(&row(MediaTrashKind::Photo, false)), "image-x-generic-symbolic");
        assert_eq!(glyph_of(&row(MediaTrashKind::Video, true)), "action-unavailable-symbolic");
    }
}
