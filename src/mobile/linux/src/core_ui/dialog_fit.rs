//! A dialog as tall as what it shows (the Linux pass, 2026-11-28, #1431). A form's dialog with a fixed height sat over
//! 200–460 px of empty sheet (a folder's share sheet with no link yet, *Invite member*, a new address); without one, an
//! `AdwDialog` takes its content's natural height only once, when presented — a stack or navigation page shown later kept
//! the first height and was cut to a scroll (measured on the Fedora VM, libadwaita 1.10), while setting `content-height`
//! on a shown dialog resizes it. So [follow] measures the dialog's child again whenever a page's scrolled content changes
//! size or a page is shown, and sets `content-height` to it; libadwaita clamps that to the window, where the page scrolls.

use adw::prelude::*;
use gtk::glib;

/// Keeps the dialog [scroll] is shown in at its child's natural height. [scroll] propagates its natural height.
pub fn follow(scroll: &gtk::ScrolledWindow) {
    scroll.connect_map(later);
    let weak = scroll.downgrade();
    scroll.vadjustment().connect_changed(move |_| {
        if let Some(w) = weak.upgrade().filter(|w| w.is_mapped()) {
            later(&w);
        }
    });
}

/// After this allocation: a resize queued from inside one is only seen at the next.
fn later(scroll: &gtk::ScrolledWindow) {
    let weak = scroll.downgrade();
    glib::idle_add_local_once(move || {
        if let Some(w) = weak.upgrade() {
            fit(&w);
        }
    });
}

fn fit(scroll: &gtk::ScrolledWindow) {
    let Some(dialog) = scroll.ancestor(adw::Dialog::static_type()).and_downcast::<adw::Dialog>() else { return };
    let Some(child) = dialog.child() else { return };
    let width = if child.width() > 0 { child.width() } else { dialog.content_width() };
    let (_, natural, _, _) = child.measure(gtk::Orientation::Vertical, width);
    if natural > 0 && natural != dialog.content_height() {
        dialog.set_content_height(natural);
    }
}
