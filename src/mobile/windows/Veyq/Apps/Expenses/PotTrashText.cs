// What a Pot's trash row says without a widget (PotTrashDialog, EntryHistoryDialog; held by ObjectTrashTextTest): the day
// it was deleted and its window, and whether that window has passed.

namespace Veyq.Apps.Expenses;

using Veyq.Bridge.Wire;
using Veyq.Core;

/// <summary>What a Pot trash's row says without a widget (PotTrashDialog): the day it was deleted and its window, and whether
/// that window has passed.</summary>
internal static class PotTrashText
{
    /// <summary>The core's word for a row past its window (PotTrash.Row.window).</summary>
    private const string ExpiredWord = "entry_not_restorable";

    /// <summary>When the row was deleted and what the core says of its window (pot_trash_until with its day, or
    /// entry_not_restorable), joined; empty where no time was served.</summary>
    public static string Dates(TrashedEntry row) => Lives.Joined([
        row.deletedText is { } deleted ? Words.TrashDeletedOn(deleted) : null,
        row.window is { } window ? Said.Notice(new Notice
        {
            msg = window,
            args = row.untilText is { } until ? [new NoticeArg.Text { text = until }] : [],
            kind = NoticeKind.Held,
        }) : null,
    ]);

    /// <summary>Whether the row's window has passed: the core said so (entry_not_restorable), so its entry says it can no longer
    /// be restored — whoever looks, a reader too; within it a READ guest is told until when, without Restore.</summary>
    public static bool Expired(TrashedEntry row) => row.window == ExpiredWord;
}
