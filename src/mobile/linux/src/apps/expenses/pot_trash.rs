//! A Pot's trash (ADR 0163 decision 4; ADR 0108 decision 6; the web's `PotTrashPanel`, Android's and Apple's
//! `PotTrashSheet`), GNOME's way: an `AdwDialog` the header's ⋯ *Trash* opens (`win.pot-trash`) — a link's Pot from its
//! guest's ⋯ menu —, over core's `PotTrash` (`PotTrash.*`, watched while the dialog is open). Its deleted entries newest
//! deleted first as a boxed list, each row its title, its line and amount, the day it was deleted and until which day it
//! can be restored, or that it no longer can (days, not moments: cr-object-trash decision 5e); *Restore* on the row where
//! the core offers it (a writer, within the window), never for a `READ` guest; a refusal (a stale restore's word among
//! them) stands under its row. It erases nothing: there is no *Delete forever*. A row opens the entry with its history
//! ([crate::apps::expenses::entry_history]). Every state is the core's; the dialog only lays it out.
use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};

use adw::prelude::*;
use gtk::glib;

use crate::bridge::{self, Watch, wire::Answer, wire::Call, wire::Notice, wire::NoticeArg, wire::NoticeKind, wire::PotTrashShown, wire::TrashedEntry,
    wire::Update, wire::Watched};
use crate::core_ui::home::glib_escape;
use crate::core_ui::{said, words};

struct Inner {
    pot: i64,
    id: Cell<Option<i64>>,
    watch: RefCell<Option<Watch>>,
    body: gtk::Box,
    window: gtk::Window,
    toasts: adw::ToastOverlay,
}

/// Opens the trash of Pot [pot] over [window]; a row's entry says what its restore did in [toasts]. The core's trash closes
/// with the dialog.
pub fn open(window: &gtk::Window, pot: i64, toasts: &adw::ToastOverlay) {
    let body = gtk::Box::new(gtk::Orientation::Vertical, 12);
    body.set_margin_top(12);
    body.set_margin_bottom(24);
    body.set_margin_start(12);
    body.set_margin_end(12);
    let clamp = adw::Clamp::builder().maximum_size(640).child(&body).build();
    let scroll = gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Never).vexpand(true).child(&clamp).build();
    let view = adw::ToolbarView::new();
    view.add_top_bar(&adw::HeaderBar::new());
    view.set_content(Some(&scroll));
    let dialog = adw::Dialog::builder().title(words::trash_title()).content_width(560).content_height(520).child(&view).build();
    dialog.set_widget_name("pot-trash");
    let inner = Rc::new(Inner { pot, id: Cell::new(None), watch: RefCell::new(None), body, window: window.clone(), toasts: toasts.clone() });
    let held = inner.clone();
    dialog.connect_closed(move |_| {
        held.watch.borrow_mut().take();
        if let Some(trash) = held.id.take() {
            bridge::send(Call::PotTrashClose { trash });
        }
    });
    inner.draw(None);
    dialog.present(Some(window));
    let weak = Rc::downgrade(&inner);
    glib::spawn_future_local(async move {
        let Ok((Answer::TrashOpened { trash }, _)) = bridge::call(&Call::PotTrashOpen { pot }).await else {
            eprintln!("veyq: the Pot's trash did not open in the core");
            return;
        };
        let Some(inner) = weak.upgrade() else {
            bridge::send(Call::PotTrashClose { trash });
            return;
        };
        inner.id.set(Some(trash));
        let Some((watch, updates)) = bridge::watch(&Watched::PotTrash { trash }) else { return };
        *inner.watch.borrow_mut() = Some(watch);
        drop(inner);
        follow(weak, updates).await;
    });
}

async fn follow(weak: Weak<Inner>, updates: async_channel::Receiver<Result<Update, bridge::Unreadable>>) {
    while let Ok(update) = updates.recv().await {
        let Some(inner) = weak.upgrade() else { return };
        match update {
            Ok(Update::PotTrash { shown, .. }) => {
                if let Some(s) = &shown {
                    eprintln!("veyq: pot trash: {} rows ({} restorable), busy {}, error {:?}, hint {}", s.rows.as_ref().map_or(-1, |r| r.len() as i64),
                        s.rows.as_ref().map_or(0, |r| r.iter().filter(|e| e.restorable).count()), s.busy.is_some(), s.error.as_ref().map(|n| &n.msg), s.hint);
                }
                inner.draw(shown.as_ref());
            }
            Ok(_) => {}
            Err(e) => eprintln!("veyq: a Pot trash update did not read: {:?}", e.0),
        }
    }
}

impl Inner {
    fn draw(self: &Rc<Self>, shown: Option<&PotTrashShown>) {
        while let Some(child) = self.body.first_child() {
            self.body.remove(&child);
        }
        let status = |title: String| adw::StatusPage::builder().icon_name("user-trash-symbolic").title(title).vexpand(true).build();
        let spinner = || adw::StatusPage::builder().child(&adw::Spinner::builder().width_request(32).height_request(32).build()).vexpand(true).build();
        let Some(s) = shown else {
            self.body.append(&spinner());
            return;
        };
        if s.failed {
            self.body.append(&status(words::trash_load_failed()));
            return;
        }
        let Some(rows) = s.rows.as_ref() else {
            self.body.append(&spinner());
            return;
        };
        if rows.is_empty() {
            self.body.append(&status(words::trash_empty()));
            return;
        }
        // a writer's says a restore makes an entry count again, a reader's not (cr-object-trash decision 6c)
        let hint = gtk::Label::builder().label(said::key(&s.hint)).wrap(true).xalign(0.0).build();
        hint.add_css_class("dim-label");
        self.body.append(&hint);
        let list = gtk::ListBox::builder().selection_mode(gtk::SelectionMode::None).build();
        list.add_css_class("boxed-list");
        let Some(trash) = self.id.get() else { return };
        for r in rows {
            list.append(&self.row(trash, r, s));
        }
        self.body.append(&list);
    }

    /// One deleted entry: its title, its line, when it was deleted and its window (or the refusal under it), its amount,
    /// *Restore* where the core offers it; activated, the entry with its history.
    fn row(self: &Rc<Self>, trash: i64, r: &TrashedEntry, s: &PotTrashShown) -> adw::ActionRow {
        let e = &r.entry;
        let id = e.row.id.clone();
        let title = e.row.title.clone().unwrap_or_else(words::pot_transfer);
        let mut lines = vec![said::line(&e.line)];
        match (&s.error_row, &s.error) {
            (Some(row), Some(error)) if *row == id => lines.push(said::notice(error)),
            _ => {
                let window = [r.deleted_text.as_deref().map(words::trash_deleted_on), window_said(r)];
                let window: Vec<String> = window.into_iter().flatten().collect();
                if !window.is_empty() {
                    lines.push(said::joined(&window));
                }
            }
        }
        let busy = s.busy.as_deref() == Some(id.as_str());
        let row = adw::ActionRow::builder().title(glib_escape(&title)).subtitle(glib_escape(&lines.join("\n"))).activatable(true).sensitive(!busy).build();
        row.set_widget_name("pot-trash-row");
        if let Some(amount) = &e.amount_text {
            let label = gtk::Label::builder().label(amount).build();
            label.add_css_class("numeric");
            row.add_suffix(&label);
        }
        if r.restorable {
            let restore = gtk::Button::builder().label(words::trash_restore()).valign(gtk::Align::Center).sensitive(s.busy.is_none()).build();
            restore.add_css_class("flat");
            let entry = id.clone();
            restore.connect_clicked(move |_| {
                let entry = entry.clone();
                glib::spawn_future_local(async move {
                    let answered = bridge::call(&Call::PotTrashRestore { trash, entry }).await.map(|(a, _)| a);
                    eprintln!("veyq: pot trash restore: {answered:?}");
                });
            });
            row.add_suffix(&restore);
        }
        row.add_suffix(&gtk::Image::from_icon_name("go-next-symbolic"));
        let (w, amount, expired) = (Rc::downgrade(self), e.amount_text.clone(), expired(r));
        row.connect_activated(move |_| {
            if let Some(i) = w.upgrade() {
                crate::apps::expenses::entry_history::open(&i.window, i.pot, &id, &title, amount.as_deref(), &i.toasts, expired);
            }
        });
        row
    }
}

/// The core's word of a row's window ([TrashedEntry::window]: `pot_trash_until` with its day, or `pot_trash_expired`); none
/// where no time was served.
fn window_said(r: &TrashedEntry) -> Option<String> {
    let msg = r.window.clone()?;
    let args = r.until_text.iter().map(|t| NoticeArg::Text { text: t.clone() }).collect();
    Some(said::notice(&Notice { msg, args, kind: NoticeKind::Held }))
}

/// Whether the row's window has passed: the core said so (`pot_trash_expired`), so its entry says it can no longer be
/// restored — whoever looks, a reader too; within it a `READ` guest is told until when, without *Restore*.
fn expired(r: &TrashedEntry) -> bool {
    r.window.as_deref() == Some(EXPIRED)
}

/// The core's word for a row past its window (`PotTrash.Row.window`).
const EXPIRED: &str = "pot_trash_expired";

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_row_the_core_says_is_past_its_window_is_expired() {
        let entry: TrashedEntry = serde_json::from_value(serde_json::json!({
            "entry": { "row": { "id": "e", "who": [], "foreignMinorUnits": 2, "status": "DELETED", "edited": false, "unsent": false }, "line": [] },
            "deletedText": "1.12.2026", "window": "pot_trash_until", "untilText": "31.12.2026", "restorable": false
        })).expect("a trash row reads");
        assert!(!expired(&entry), "a reader within the window: not expired, though it offers no Restore");
        let past = TrashedEntry { window: Some(EXPIRED.into()), ..entry.clone() };
        assert!(expired(&past));
        let unserved = TrashedEntry { window: None, until_text: None, ..entry };
        assert!(!expired(&unserved));
        assert_eq!(window_said(&unserved), None);
    }
}
