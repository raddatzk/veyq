// What a Memory's media trash shows without a widget (MediaTrashDialog; held by ObjectTrashTextTest):
// the glyph of a medium without its picture.

namespace Veyq.Apps.Memories;

using Veyq.Bridge.Wire;

/// <summary>What a media trash's tile shows without a widget (MediaTrashDialog): the glyph of a medium without its picture.</summary>
internal static class MediaTrashText
{
    /// <summary>Segoe Fluent Icons' glyph a tile without its picture shows: a blocked medium's sign, a track's map pin, a
    /// music track's note, else its picture's kind.</summary>
    public static string Glyph(TrashedMedium row) => row.blocked ? "\uE733" : row.kind switch
    {
        MediaTrashKind.Track => "\uE707",
        MediaTrashKind.Music => "\uE8D6",
        MediaTrashKind.Video => "\uE714",
        MediaTrashKind.Photo => "\uE91B",
    };
}
