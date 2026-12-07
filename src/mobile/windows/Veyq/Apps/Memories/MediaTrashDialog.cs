// A Memory's or a chapter's media trash (ADR 0163 decisions 2 and 3; the web's Trash tab, Android's and Apple's
// MediaTrashSheet, Linux's media_trash.rs), Fluent's way — Photos' grid with Explorer's check boxes: a ContentDialog the
// header's More → Trash opens, over core's MediaTrash (MediaTrash.*, watched while the dialog is open). The trashed media
// newest deleted first as square tiles at the core's frames (View.Tiles, the level's tiles' grid, LevelTiles) — a photo's
// or a video's thumbnail cut to its middle square (MediaTrash.Tile, held while the dialog is open), a GPX track's or a
// music track's glyph with its name, a blocked medium's sign —, each with its check over the corner and the day it is
// kept until under it (the server's window, media_trash_until). A click (Enter, Space) turns its check; its context menu
// (a right click, Shift+F10) offers Restore and Delete forever for that one; the CommandBar under the grid selects all or
// none, says how many are selected and restores or deletes the selection forever. WinUI shows one ContentDialog at a
// time, so "Delete forever?" is asked in place of that bar (the core's purging and its question); what the core refused
// stands above the grid, one line per reason. Every state is the core's; the dialog only lays it out.

namespace Veyq.Apps.Memories;

using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Veyq.Bridge;
using Veyq.Bridge.Wire;
using Veyq.Core;

internal sealed class MediaTrashDialog
{
    /// <summary>The grid's width in effective pixels: the dialog's content is a size of its own (a frame sized from its
    /// layout inside a ContentDialog's scroller collapsed, src/mobile/CLAUDE.md § Traps).</summary>
    private const double GridWidth = 640;
    /// <summary>The grid's scroll at most this high, less where the window is lower: the dialog's title, its bar under the
    /// grid (or the question in its place) and its Done must fit beside it (on a 720 px window the question's buttons
    /// were cut off under a 460 px scroll).</summary>
    private const double GridHeight = 460;
    /// <summary>What the dialog takes beside the grid's scroll: its title and the hint's margins, the bar or the question,
    /// its button row.</summary>
    private const double Chrome = 340;
    /// <summary>The line under a tile, its day (TileGrid's labelHeight).</summary>
    private const double LabelHeight = 28;
    /// <summary>The edge a tile's picture is decoded at: twice the core's largest square.</summary>
    private const int TileEdge = 320;

    private readonly Window _window;
    private readonly StackPanel _body = new() { Spacing = 12, Padding = new Thickness(0, 0, 16, 0) };
    private readonly Grid _foot = new();
    private long? _id;
    private Watch? _watch;
    private bool _closed;
    private MediaTrashShown? _shown;
    /// <summary>The core opened no trash (Answer.Refused: the page offers none now, offline).</summary>
    private bool _refused;
    /// <summary>The core's frames for a count of tiles at <see cref="GridWidth"/>, asked once per count.</summary>
    private (int Count, Answer.Tiles Tiles)? _frames;
    private int _framesAsked;
    private readonly Dictionary<string, ImageSource> _tiles = [];
    private readonly HashSet<string> _reading = [];
    private readonly Dictionary<string, List<Image>> _waiting = [];

    private MediaTrashDialog(Window window) => _window = window;

    /// <summary>Opens the media trash of gallery <paramref name="gallery"/> over <paramref name="window"/>; the core's
    /// trash closes with it.</summary>
    public static void Open(Window window, long gallery) => new MediaTrashDialog(window).Show(gallery);

    private async void Show(long gallery)
    {
        if (Dialogs.Open) return;
        var scroll = new ScrollViewer
        {
            Content = _body,
            Width = GridWidth + 16,
            Height = Math.Clamp(_window.Bounds.Height - Chrome, 200, GridHeight),
            HorizontalScrollMode = ScrollMode.Disabled,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        };
        var content = new Grid { RowSpacing = 8 };
        content.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        content.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        content.Children.Add(scroll);
        Grid.SetRow(_foot, 1);
        content.Children.Add(_foot);
        var dialog = new ContentDialog
        {
            Title = Words.TrashTitle(),
            CloseButtonText = Words.ShareDone(),
            DefaultButton = ContentDialogButton.Close,
            Content = content,
        };
        dialog.Resources["ContentDialogMaxWidth"] = GridWidth + 96;
        dialog.Resources["ContentDialogMaxHeight"] = GridHeight + 260;
        AutomationProperties.SetAutomationId(dialog, "media-trash");
        Draw();
        Watch(gallery);
        await Dialogs.Show(_window, dialog);
        _closed = true;
        _watch?.Dispose();
        if (_id is { } trash) Act.Send(new Call.MediaTrashClose { trash = trash });
    }

    private async void Watch(long gallery)
    {
        Answer answer;
        try
        {
            (answer, _) = await Core.CallAsync(new Call.MediaTrashOpen { gallery = gallery });
        }
        catch (Exception e)
        {
            Log.Write($"the media trash did not open in the core ({e.GetType().Name})");
            return;
        }
        if (answer is not Answer.TrashOpened { trash: var trash })
        {
            // refused where the page offers none (offline, not a member's): the dialog says it did not open
            Log.Write($"the media trash did not open in the core ({answer.GetType().Name})");
            _refused = true;
            Draw();
            return;
        }
        if (_closed)
        {
            Act.Send(new Call.MediaTrashClose { trash = trash });
            return;
        }
        _id = trash;
        _watch = Core.Watch(new Watched.MediaTrash { trash = trash }, update =>
        {
            if (_closed || update is not Update.MediaTrash t) return;
            _shown = t.shown;
            if (t.shown is { } s)
            {
                Log.Write($"media trash: {s.rows?.Count ?? -1} rows, {s.selected.Count} selected, busy {s.busy}, purging {s.purging?.Count ?? 0}, said {string.Join(",", s.said.Select(n => n.msg))}");
            }
            Draw();
        }, e => Log.Write($"a media trash update: {e.Message}"));
    }

    private void Draw()
    {
        _body.Children.Clear();
        _foot.Children.Clear();
        if (_shown is not { } s)
        {
            _body.Children.Add(_refused ? Note(Words.TrashLoadFailed(), "media-trash-failed") : new ProgressRing { IsActive = true });
            return;
        }
        // what the last restore or purge refused, one line per reason (the core's said)
        var i = 0;
        foreach (var line in s.said)
        {
            var said = Note(Said.Notice(line), $"media-trash-said:{i++}");
            said.Foreground = (Brush)Application.Current.Resources["SystemFillColorCriticalBrush"];
            _body.Children.Add(said);
        }
        if (s.rows is not { } rows)
        {
            _body.Children.Add(s.failed ? Note(Words.TrashLoadFailed(), "media-trash-failed") : new ProgressRing { IsActive = true });
            return;
        }
        if (rows.Count == 0)
        {
            _body.Children.Add(Note(Words.TrashEmpty(), "media-trash-empty"));
            return;
        }
        var hint = Note(Words.MediaTrashHint(), "media-trash-hint");
        hint.Foreground = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"];
        _body.Children.Add(hint);
        _body.Children.Add(Tiles(rows, s));
        _foot.Children.Add(s.purging is { } purging ? AskPurge(purging, s) : Bar(s));
    }

    private static TextBlock Note(string text, string id)
    {
        var t = new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap };
        AutomationProperties.SetAutomationId(t, id);
        return t;
    }

    /// <summary>The tiles at the core's frames for their count (View.Tiles at <see cref="GridWidth"/>, asked once per count;
    /// drawn again once the frames arrive).</summary>
    private FrameworkElement Tiles(IReadOnlyList<TrashedMedium> rows, MediaTrashShown s)
    {
        var canvas = new Canvas { Width = GridWidth };
        AutomationProperties.SetAutomationId(canvas, "media-trash-grid");
        AutomationProperties.SetName(canvas, Words.TrashTitle());
        if (_frames is not { } f || f.Count != rows.Count)
        {
            AskFrames(rows.Count);
            canvas.Height = 160;
            return canvas;
        }
        var bottom = 0.0;
        for (var n = 0; n < rows.Count && n < f.Tiles.frames.Count; n++)
        {
            var frame = f.Tiles.frames[n];
            // a tile sits in a Border placed at its frame (src/mobile/CLAUDE.md § Each platform's guidelines), as the level's
            var cell = new Border { Width = frame.size, Height = frame.size + LabelHeight, Child = Tile(rows[n], frame.size, s) };
            Canvas.SetLeft(cell, frame.x);
            Canvas.SetTop(cell, frame.y);
            canvas.Children.Add(cell);
            bottom = Math.Max(bottom, frame.y + frame.size + LabelHeight);
        }
        canvas.Height = Math.Ceiling(bottom);
        return canvas;
    }

    private async void AskFrames(int count)
    {
        var ask = ++_framesAsked;
        try
        {
            var (answer, _) = await Core.CallAsync(new Call.ViewTiles { width = GridWidth, count = count, labelHeight = LabelHeight });
            if (_closed || ask != _framesAsked) return;
            if (answer is not Answer.Tiles t)
            {
                Log.Write($"View.Tiles answered {answer.GetType().Name}");
                return;
            }
            _frames = (count, t);
            Log.Write($"media trash tiles laid out: {count} in {t.columns} columns");
            Draw();
        }
        catch (Exception e)
        {
            // an exception out of an async void would end the app in combase, with nothing in the log
            Log.Write($"View.Tiles failed ({e.GetType().Name})");
        }
    }

    /// <summary>One trashed medium: its thumbnail filling the square (a video's play badge on it), else its kind's glyph with
    /// its name; its check over the corner (the core's selection), the day it is kept until under it. A click turns its
    /// check; its context menu offers Restore (where the core does) and Delete forever for this one.</summary>
    private Button Tile(TrashedMedium row, double size, MediaTrashShown s)
    {
        var title = Said.Piece(row.title);
        var selected = s.selected.Contains(row.mediaId);
        var face = new Grid { Width = size, Height = size };
        var square = new Border
        {
            Width = size,
            Height = size,
            CornerRadius = new CornerRadius(8),
            Background = (Brush)Application.Current.Resources["CardBackgroundFillColorDefaultBrush"],
            BorderBrush = (Brush)Application.Current.Resources["CardStrokeColorDefaultBrush"],
            BorderThickness = new Thickness(1),
            Child = face,
        };
        if (row.tile is { } blob && !row.blocked)
        {
            // cut to its middle square by the frame: UniformToFill in a square
            var image = new Image { Stretch = Stretch.UniformToFill, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
            face.Children.Add(image);
            ShowTile(image, row, blob);
            if (row.kind == MediaTrashKind.Video)
            {
                var badge = HomeView.Glyph("\uE768");
                badge.FontSize = 16;
                badge.Foreground = new SolidColorBrush(Microsoft.UI.Colors.White);
                badge.HorizontalAlignment = HorizontalAlignment.Left;
                badge.VerticalAlignment = VerticalAlignment.Bottom;
                badge.Margin = new Thickness(8);
                face.Children.Add(badge);
            }
        }
        else
        {
            var glyph = HomeView.Glyph(MediaTrashText.Glyph(row));
            glyph.FontSize = Math.Min(32, size / 4);
            glyph.Foreground = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"];
            glyph.HorizontalAlignment = HorizontalAlignment.Center;
            var stack = new StackPanel { Spacing = 6, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(8) };
            stack.Children.Add(glyph);
            // a medium without a picture says what it is called: its sealed name, else its kind's word (never "item N")
            if (row.tile is null)
            {
                stack.Children.Add(new TextBlock
                {
                    Text = title,
                    TextAlignment = TextAlignment.Center,
                    TextWrapping = TextWrapping.Wrap,
                    MaxLines = 2,
                    TextTrimming = TextTrimming.CharacterEllipsis,
                    Style = (Style)Application.Current.Resources["CaptionTextBlockStyle"],
                });
            }
            face.Children.Add(stack);
        }
        // the check over the cover's corner, Explorer's, read as the tile's toggle state
        var corner = new Grid();
        corner.Children.Add(square);
        corner.Children.Add(new CheckBox
        {
            IsChecked = selected, IsHitTestVisible = false, IsTabStop = false, MinWidth = 0, Margin = new Thickness(6),
            HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Top,
        });
        var column = new StackPanel { Spacing = 2 };
        column.Children.Add(corner);
        if (row.untilText is { } until)
        {
            column.Children.Add(new TextBlock
            {
                Text = Words.MediaTrashUntil(until),
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(2, 4, 2, 0),
                Style = (Style)Application.Current.Resources["CaptionTextBlockStyle"],
                Foreground = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"],
            });
        }
        var tile = new Button
        {
            Content = column,
            Padding = new Thickness(0),
            BorderThickness = new Thickness(0),
            Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            VerticalAlignment = VerticalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Left,
            VerticalContentAlignment = VerticalAlignment.Top,
            IsEnabled = !s.busy,
        };
        AutomationProperties.SetAutomationId(tile, $"media-trash-tile:{row.mediaId}");
        AutomationProperties.SetName(tile, row.untilText is { } u ? $"{title}, {Said.Key(row.kindWord)}, {Words.MediaTrashUntil(u)}" : $"{title}, {Said.Key(row.kindWord)}");
        AutomationProperties.SetItemStatus(tile, selected ? Selection.CheckedStatus : "");
        ToolTipService.SetToolTip(tile, title);
        var id = row.mediaId;
        tile.Click += (_, _) => { if (_id is { } trash) Act.Send(new Call.MediaTrashToggle { trash = trash, mediaId = id }); };
        tile.ContextFlyout = Menu(row);
        return tile;
    }

    /// <summary>A tile's context menu: Restore where the core offers it, and Delete forever.</summary>
    private MenuFlyout Menu(TrashedMedium row)
    {
        var menu = new MenuFlyout();
        var id = row.mediaId;
        if (row.restorable)
        {
            var restore = new MenuFlyoutItem { Text = Words.TrashRestore(), Icon = new SymbolIcon(Symbol.Undo) };
            AutomationProperties.SetAutomationId(restore, "media-trash-tile-restore");
            restore.Click += (_, _) => Restore([id]);
            menu.Items.Add(restore);
        }
        var purge = new MenuFlyoutItem { Text = Words.TrashPurge(), Icon = new SymbolIcon(Symbol.Delete) };
        AutomationProperties.SetAutomationId(purge, "media-trash-tile-purge");
        purge.Click += (_, _) => AskPurge([id]);
        menu.Items.Add(purge);
        return menu;
    }

    /// <summary>The CommandBar under the grid as the state says: all or none, the count, a write running, the selection's
    /// Restore and Delete forever.</summary>
    private FrameworkElement Bar(MediaTrashShown s)
    {
        var count = new TextBlock { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(8, 0, 8, 0), Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"] };
        if (s.selected.Count > 0) count.Text = Said.Notice(s.selectedCount);
        AutomationProperties.SetAutomationId(count, "media-trash-count");
        AutomationProperties.SetLiveSetting(count, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        var start = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
        start.Children.Add(count);
        if (s.busy) start.Children.Add(new ProgressRing { IsActive = true, Width = 16, Height = 16 });
        var bar = new CommandBar { DefaultLabelPosition = CommandBarDefaultLabelPosition.Right, HorizontalAlignment = HorizontalAlignment.Stretch, Content = start, IsDynamicOverflowEnabled = false };
        var picked = s.selected.Count > 0 && !s.busy;
        bar.PrimaryCommands.Add(Command(s.allSelected ? Words.SelectNone() : Words.SelectAll(), "media-trash-all", Symbol.SelectAll, !s.busy,
            () => { if (_id is { } trash) Act.Send(new Call.MediaTrashToggleAll { trash = trash }); }));
        var selected = s.selected.ToList();
        bar.PrimaryCommands.Add(Command(Words.TrashRestore(), "media-trash-restore", Symbol.Undo, picked, () => Restore(selected)));
        bar.PrimaryCommands.Add(Command(Words.TrashPurge(), "media-trash-purge", Symbol.Delete, picked, () => AskPurge(selected)));
        return bar;
    }

    private static AppBarButton Command(string label, string automationId, Symbol symbol, bool enabled, Action act)
    {
        var b = new AppBarButton { Label = label, Icon = new SymbolIcon(symbol), IsEnabled = enabled };
        AutomationProperties.SetAutomationId(b, automationId);
        b.Click += (_, _) => act();
        return b;
    }

    /// <summary>Restores <paramref name="ids"/> (one tile's, or the selection): what the core refused arrives in its state's said.</summary>
    private async void Restore(IReadOnlyList<string> ids)
    {
        if (_id is not { } trash || ids.Count == 0) return;
        try
        {
            var (answer, _) = await Core.CallAsync(new Call.MediaTrashRestore { trash = trash, mediaIds = ids });
            Log.Write($"media trash restore of {ids.Count}: {answer.GetType().Name}");
        }
        catch (Exception e)
        {
            Log.Write($"MediaTrash.Restore failed ({e.GetType().Name})");
        }
    }

    /// <summary>Delete forever of <paramref name="ids"/> asked first: the core's purging and its question, drawn in place
    /// of the bar (<see cref="AskPurge(IReadOnlyList{string}, MediaTrashShown)"/>).</summary>
    private void AskPurge(IReadOnlyList<string> ids)
    {
        if (_id is { } trash && ids.Count > 0) Act.Send(new Call.MediaTrashAskPurge { trash = trash, mediaIds = ids });
    }

    /// <summary>"Delete forever?" in place of the bar, the core's question naming how many; confirmed, the media the question
    /// named go to the core (MediaTrash.Purge), else it is cancelled (MediaTrash.CancelPurge).</summary>
    private FrameworkElement AskPurge(IReadOnlyList<string> purging, MediaTrashShown s)
    {
        var panel = new StackPanel { Spacing = 8, Padding = new Thickness(12), CornerRadius = new CornerRadius(4) };
        panel.Background = (Brush)Application.Current.Resources["CardBackgroundFillColorDefaultBrush"];
        AutomationProperties.SetAutomationId(panel, "media-trash-purge-ask");
        panel.Children.Add(new TextBlock { Text = Words.TrashPurgeConfirmTitle(), Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"] });
        if (s.purgeQuestion is { } q) panel.Children.Add(Note(Said.Notice(q), "media-trash-purge-question"));
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var confirm = new Button { Content = Words.TrashPurge(), Style = (Style)Application.Current.Resources["AccentButtonStyle"], IsEnabled = !s.busy };
        AutomationProperties.SetAutomationId(confirm, "media-trash-purge-confirm");
        var ids = purging.ToList();
        confirm.Click += async (_, _) =>
        {
            if (_id is not { } trash) return;
            try
            {
                var (answer, _) = await Core.CallAsync(new Call.MediaTrashPurge { trash = trash, mediaIds = ids });
                Log.Write($"media trash purge of {ids.Count}: {answer.GetType().Name}");
            }
            catch (Exception e)
            {
                Log.Write($"MediaTrash.Purge failed ({e.GetType().Name})");
            }
        };
        var cancel = new Button { Content = Words.TrashCancel() };
        AutomationProperties.SetAutomationId(cancel, "media-trash-purge-cancel");
        cancel.Click += (_, _) => { if (_id is { } trash) Act.Send(new Call.MediaTrashCancelPurge { trash = trash }); };
        buttons.Children.Add(confirm);
        buttons.Children.Add(cancel);
        panel.Children.Add(buttons);
        return panel;
    }

    /// <summary>Shows tile <paramref name="blob"/> of <paramref name="row"/> in <paramref name="image"/>: held while the
    /// dialog is open, else read (MediaTrash.Tile) once for every image that waits for it.</summary>
    private async void ShowTile(Image image, TrashedMedium row, string blob)
    {
        if (_tiles.TryGetValue(blob, out var held))
        {
            image.Source = held;
            return;
        }
        if (!_waiting.TryGetValue(blob, out var waiting)) _waiting[blob] = waiting = [];
        waiting.Add(image);
        if (!_reading.Add(blob) || _id is not { } trash) return;
        try
        {
            var (answer, bytes) = await Core.CallAsync(new Call.MediaTrashTile { trash = trash, mediaId = row.mediaId });
            if (answer is not Answer.Bytes || bytes is null)
            {
                Log.Write($"MediaTrash.Tile answered {answer.GetType().Name}");
                return;
            }
            var source = await MemoryPage.Decoded(bytes, TileEdge);
            if (_closed) return;
            _tiles[blob] = source;
            if (_waiting.TryGetValue(blob, out var those)) foreach (var i in those) i.Source = source;
        }
        catch (Exception e)
        {
            // an exception out of an async void would end the app in combase, with nothing in the log
            Log.Write($"a trashed tile was not shown ({e.GetType().Name} 0x{e.HResult:X8})");
        }
        finally
        {
            _reading.Remove(blob);
            _waiting.Remove(blob);
        }
    }
}
