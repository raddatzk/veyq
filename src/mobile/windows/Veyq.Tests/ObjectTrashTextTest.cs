using Microsoft.VisualStudio.TestTools.UnitTesting;
using Veyq.Apps.Expenses;
using Veyq.Apps.Memories;
using Veyq.Bridge.Wire;

namespace Veyq.Tests;

/// <summary>What an object's own trash says without a widget (ADR 0163; PotTrashText, MediaTrashText): a Pot's row past its
/// window by the core's word alone — a READ guest within it is not told it can no longer be restored —, and a medium
/// without its picture by its kind's glyph.</summary>
[TestClass]
public sealed class ObjectTrashTextTest
{
    private static TrashedEntry Entry(string? window, bool restorable) => new()
    {
        entry = new ShownEntry
        {
            row = new EntryRow
            {
                id = "e", kind = PotViewKind.Expense, title = "Dinner", date = "2026-12-01", category = null, who = [], amount = null,
                foreignAmount = null, foreignCurrency = null, foreignMinorUnits = 2, status = LedgerStatus.Deleted, edited = false, unsent = false,
            },
            line = [], badge = null, unsentMark = null, amountText = null,
        },
        deletedText = "1.12.2026",
        window = window,
        untilText = window == "pot_trash_until" ? "31.12.2026" : null,
        restorable = restorable,
    };

    [TestMethod]
    public void OnlyARowTheCoreSaysIsPastItsWindowIsExpired()
    {
        Assert.IsFalse(PotTrashText.Expired(Entry("pot_trash_until", restorable: false)), "a reader within the window: not expired, though it offers no Restore");
        Assert.IsFalse(PotTrashText.Expired(Entry("pot_trash_until", restorable: true)));
        Assert.IsTrue(PotTrashText.Expired(Entry("entry_not_restorable", restorable: false)));
        Assert.IsFalse(PotTrashText.Expired(Entry(null, restorable: false)), "no time served: not expired");
    }

    private static TrashedMedium Medium(MediaTrashKind kind, bool blocked) => new()
    {
        mediaId = "m", kind = kind, title = new Piece.Plain { text = "t" }, kindWord = "media_kind_photo", tile = null, aspect = 1,
        blocked = blocked, restorable = !blocked, deletedText = null, untilText = null,
    };

    [TestMethod]
    public void AMediumWithoutItsPictureShowsItsKindsGlyphAndABlockedOneTheSign()
    {
        Assert.AreEqual("\uE707", MediaTrashText.Glyph(Medium(MediaTrashKind.Track, false)));
        Assert.AreEqual("\uE8D6", MediaTrashText.Glyph(Medium(MediaTrashKind.Music, false)));
        Assert.AreEqual("\uE91B", MediaTrashText.Glyph(Medium(MediaTrashKind.Photo, false)));
        Assert.AreEqual("\uE733", MediaTrashText.Glyph(Medium(MediaTrashKind.Video, true)));
    }
}
