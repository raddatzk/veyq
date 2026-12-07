//! An entry's history (the web's `EntryHistory.vue`), GNOME's way: an `AdwDialog` headed by the entry's title and
//! amount, listing every revision the Pot holds, newest first — what it said, who wrote it and when (`Pot.History`, each
//! line the core's `historyLine`). A deleted entry says so, until when it can be restored (its receipts' erasure) — by
//! the window, whoever looks: a `READ` guest within it is told until when, not that it can no longer be (the trash row's
//! `expired`, on the core's clock) — and offers a writer Restore (`Pot.Restore`); the dialog closes once the restore was
//! stored, and a refusal is a toast in it. A row of the Pot's trash ([crate::apps::expenses::pot_trash]) opens this
//! dialog; a live entry's opens the entry editor ([crate::apps::expenses::entry_editor]), which takes the same list as its
//! history page ([page]).
use std::rc::Rc;

use adw::prelude::*;
use gtk::glib;

use crate::bridge::{self, wire::Answer, wire::Call, wire::HistoryShown};
use crate::core_ui::home::glib_escape;
use crate::core_ui::{said, words};

struct Inner {
    /// The dialog it is shown in; None for the editor's page.
    dialog: Option<adw::Dialog>,
    content: gtk::Box,
    toasts: adw::ToastOverlay,
}

/// Opens entry [entry]'s history in Pot [pot] over [parent]: [title] and [amount] head it, [expired] whether its window
/// has passed (its trash row's); [said] takes the restore's outcome once the dialog closed.
pub fn open(parent: &impl IsA<gtk::Widget>, pot: i64, entry: &str, title: &str, amount: Option<&str>, said: &adw::ToastOverlay, expired: bool) {
    let bar = adw::HeaderBar::new();
    bar.set_title_widget(Some(&adw::WindowTitle::new(title, amount.unwrap_or_default())));
    let content = gtk::Box::new(gtk::Orientation::Vertical, 18);
    content.set_margin_top(12);
    content.set_margin_bottom(24);
    content.set_margin_start(12);
    content.set_margin_end(12);
    content.append(&adw::Spinner::builder().width_request(32).height_request(32).halign(gtk::Align::Center).build());
    let clamp = adw::Clamp::builder().maximum_size(560).child(&content).build();
    let scroll = gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Never).propagate_natural_height(true).child(&clamp).build();
    let view = adw::ToolbarView::new();
    view.add_top_bar(&bar);
    view.set_content(Some(&scroll));
    let toasts = adw::ToastOverlay::new();
    toasts.set_child(Some(&view));
    let dialog = adw::Dialog::builder().child(&toasts).content_width(480).content_height(520).title(title).build();
    let inner = Rc::new(Inner { dialog: Some(dialog.clone()), content, toasts });
    // the dialog holds its state while it is open; the answers reach it weakly
    let held = std::cell::RefCell::new(Some(inner.clone()));
    dialog.connect_closed(move |_| {
        held.borrow_mut().take();
    });
    dialog.present(Some(parent));
    load(&inner, pot, entry, said, expired);
}

/// Entry [entry]'s history in Pot [pot] as a page of the entry editor's navigation (ADR 0123's Consequences, Expenses whole); [toasts] the
/// editor's.
pub fn page(pot: i64, entry: &str, toasts: &adw::ToastOverlay) -> adw::NavigationPage {
    let content = gtk::Box::new(gtk::Orientation::Vertical, 18);
    content.set_margin_top(12);
    content.set_margin_bottom(24);
    content.set_margin_start(12);
    content.set_margin_end(12);
    content.append(&adw::Spinner::builder().width_request(32).height_request(32).halign(gtk::Align::Center).build());
    let clamp = adw::Clamp::builder().maximum_size(560).child(&content).build();
    let scroll = gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Never).vexpand(true).child(&clamp).build();
    let view = adw::ToolbarView::new();
    view.add_top_bar(&adw::HeaderBar::new());
    view.set_content(Some(&scroll));
    let page = adw::NavigationPage::new(&view, &words::history_show());
    let inner = Rc::new(Inner { dialog: None, content, toasts: toasts.clone() });
    // the page holds its state while it is shown; the answer reaches it weakly
    let held = std::cell::RefCell::new(Some(inner.clone()));
    page.connect_hidden(move |_| {
        held.borrow_mut().take();
    });
    // a live entry's: it has no window
    load(&inner, pot, entry, toasts, false);
    page
}

fn load(inner: &Rc<Inner>, pot: i64, entry: &str, said: &adw::ToastOverlay, expired: bool) {
    let (w, entry, said) = (Rc::downgrade(inner), entry.to_owned(), said.clone());
    glib::spawn_future_local(async move {
        let answered = bridge::call(&Call::PotHistory { pot, entry: entry.clone() }).await.map(|(a, _)| a);
        let Some(i) = w.upgrade() else { return };
        match answered {
            Ok(Answer::EntryHistory { rows, deleted, restorable, until_text: until, .. }) => {
                eprintln!("veyq: entry history: {} revision(s), deleted {deleted}, restorable {restorable}", rows.len());
                i.show(&rows, deleted, restorable, expired, until, pot, &entry, &said);
            }
            other => {
                eprintln!("veyq: Pot.History answered {other:?}");
                if let Some(d) = &i.dialog {
                    d.close();
                }
            }
        }
    });
}

impl Inner {
    #[allow(clippy::too_many_arguments)]
    fn show(self: &Rc<Self>, rows: &[HistoryShown], deleted: bool, restorable: bool, expired: bool, until: Option<String>, pot: i64, entry: &str, said: &adw::ToastOverlay) {
        while let Some(child) = self.content.first_child() {
            self.content.remove(&child);
        }
        if deleted {
            // its restore sentence only where Restore is offered: a reader, or past the window, reads none (ADR 0163 decision 4)
            let mut lines = vec![if restorable { words::entry_deleted_hint() } else { words::entry_deleted_hint_reader() }];
            match until {
                // a reader is told the window too, as the trash's row tells it: only past it can it no longer be restored
                Some(t) if !expired => lines.push(words::entry_restorable_until(&t)),
                Some(_) => lines.push(words::entry_not_restorable()),
                None => {}
            }
            for l in lines {
                self.content.append(&gtk::Label::builder().label(l).wrap(true).xalign(0.0).build());
            }
        }
        // the editor's page is headed "History" by its header bar already; the dialog's header is the entry's
        let history = adw::PreferencesGroup::new();
        if self.dialog.is_some() {
            history.set_title(&words::history_show());
        }
        for r in rows {
            let by = r.writer.clone().unwrap_or_else(words::history_unknown_writer);
            let row = adw::ActionRow::builder()
                .title(glib_escape(&said::line(&r.line)))
                .subtitle(glib_escape(&words::history_by(&by, &r.at_text)))
                .build();
            history.add(&row);
        }
        self.content.append(&history);
        if restorable {
            let restore = gtk::Button::builder().label(words::entry_restore()).halign(gtk::Align::Center).build();
            restore.add_css_class("pill");
            restore.add_css_class("suggested-action");
            let (w, entry, said) = (Rc::downgrade(self), entry.to_owned(), said.clone());
            restore.connect_clicked(move |button| {
                button.set_sensitive(false);
                let (w, entry, said, button) = (w.clone(), entry.clone(), said.clone(), button.clone());
                glib::spawn_future_local(async move {
                    let answered = bridge::call(&Call::PotRestore { pot, entry }).await.map(|(a, _)| a);
                    eprintln!("veyq: pot restore: {answered:?}");
                    let Some(i) = w.upgrade() else {
                        crate::core_ui::header::say(&said, answered, "Pot.Restore");
                        return;
                    };
                    match answered {
                        Ok(Answer::Said { notice: None }) => {
                            if let Some(d) = &i.dialog {
                                d.close();
                            }
                        }
                        other => {
                            button.set_sensitive(true);
                            crate::core_ui::header::say(&i.toasts, other, "Pot.Restore");
                        }
                    }
                });
            });
            self.content.append(&restore);
        }
    }
}
