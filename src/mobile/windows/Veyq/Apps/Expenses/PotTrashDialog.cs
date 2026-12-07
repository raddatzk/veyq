// A Pot's trash (ADR 0163 decision 4; ADR 0108 decision 6; the web's PotTrashPanel, Android's and Apple's PotTrashSheet,
// Linux's pot_trash.rs), Fluent's way, as the space's trash draws its rows (TrashDialog): a ContentDialog the header's
// More → Trash opens — a link's Pot from its guest's bar's More —, over core's PotTrash (PotTrash.*, watched while the
// dialog is open). Its deleted entries newest deleted first, each a card with its title, its line and amount, the day it
// was deleted and until which day it can be restored, or that it no longer can (days, not moments); Restore on the card
// where the core offers it (a writer, within the window), never for a READ guest; a refusal (a stale restore's word among
// them) stands under its row. It erases nothing: there is no Delete forever. A card's History opens the entry with its
// history (EntryHistoryDialog): WinUI shows one ContentDialog at a time, so the trash steps aside for it and comes back
// when it closes, the core's trash held open meanwhile. Every state is the core's; the dialog only lays it out.

namespace Veyq.Apps.Expenses;

using System;
using System.Linq;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Veyq.Bridge;
using Veyq.Bridge.Wire;
using Veyq.Core;

internal sealed class PotTrashDialog
{
    private readonly Window _window;
    private readonly long _pot;
    private readonly Action<Spoken> _say;
    private StackPanel _rows = new();
    private long? _id;
    private Watch? _watch;
    private bool _closed;
    private PotTrashShown? _shown;
    /// <summary>The dialog open now, and the history its card asked for (opened once the dialog stepped aside).</summary>
    private ContentDialog? _dialog;
    private Func<Task>? _next;

    private PotTrashDialog(Window window, long pot, Action<Spoken> say) => (_window, _pot, _say) = (window, pot, say);

    /// <summary>Opens the trash of Pot <paramref name="pot"/> over <paramref name="window"/>; a deleted entry's history says
    /// what its restore did through <paramref name="say"/>. The core's trash closes with the dialog.</summary>
    public static void Open(Window window, long pot, Action<Spoken> say) => new PotTrashDialog(window, pot, say).Show();

    private async void Show()
    {
        if (Dialogs.Open) return;
        Watch();
        try
        {
            while (!_closed)
            {
                // built per open: a control's content is never reused under a new dialog (Dialogs)
                _rows = new StackPanel { Spacing = 8 };
                _dialog = new ContentDialog
                {
                    Title = Words.TrashTitle(),
                    CloseButtonText = Words.ShareDone(),
                    DefaultButton = ContentDialogButton.Close,
                    Content = new ScrollViewer { Content = _rows, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Padding = new Thickness(0, 0, 16, 0), MinWidth = 480 },
                };
                AutomationProperties.SetAutomationId(_dialog, "pot-trash");
                Draw();
                await Dialogs.Show(_window, _dialog);
                _dialog = null;
                if (_next is not { } next) break;
                _next = null;
                await next();
            }
        }
        catch (Exception e)
        {
            // an exception out of an async void would end the app in combase, with nothing in the log
            Log.Write($"the Pot's trash failed ({e.GetType().Name})");
        }
        _closed = true;
        _watch?.Dispose();
        if (_id is { } trash) Act.Send(new Call.PotTrashClose { trash = trash });
    }

    private async void Watch()
    {
        Answer answer;
        try
        {
            (answer, _) = await Core.CallAsync(new Call.PotTrashOpen { pot = _pot });
        }
        catch (Exception e)
        {
            Log.Write($"the Pot's trash did not open in the core ({e.GetType().Name})");
            return;
        }
        if (answer is not Answer.TrashOpened { trash: var trash })
        {
            Log.Write($"the Pot's trash did not open in the core ({answer.GetType().Name})");
            return;
        }
        if (_closed)
        {
            Act.Send(new Call.PotTrashClose { trash = trash });
            return;
        }
        _id = trash;
        _watch = Core.Watch(new Watched.PotTrash { trash = trash }, update =>
        {
            if (_closed || update is not Update.PotTrash t) return;
            _shown = t.shown;
            if (t.shown is { } s)
            {
                Log.Write($"pot trash: {s.rows?.Count ?? -1} rows ({s.rows?.Count(r => r.restorable) ?? 0} restorable), busy {s.busy is not null}, error {s.error?.msg}, hint {s.hint}");
            }
            Draw();
        }, e => Log.Write($"a Pot trash update: {e.Message}"));
    }

    private void Draw()
    {
        _rows.Children.Clear();
        if (_shown is not { } s || _id is not { } trash)
        {
            _rows.Children.Add(new ProgressRing { IsActive = true });
            return;
        }
        if (s.failed)
        {
            _rows.Children.Add(Note(Words.TrashLoadFailed(), "pot-trash-failed"));
            return;
        }
        if (s.rows is not { } rows)
        {
            _rows.Children.Add(new ProgressRing { IsActive = true });
            return;
        }
        if (rows.Count == 0)
        {
            _rows.Children.Add(Note(Words.TrashEmpty(), "pot-trash-empty"));
            return;
        }
        // a writer's says a restore makes an entry count again, a reader's not
        var hint = Note(Said.Key(s.hint), "pot-trash-hint");
        hint.Foreground = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"];
        _rows.Children.Add(hint);
        foreach (var row in rows) _rows.Children.Add(Row(row, s, trash));
    }

    private static TextBlock Note(string text, string id)
    {
        var t = new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap };
        AutomationProperties.SetAutomationId(t, id);
        return t;
    }

    /// <summary>One deleted entry as a card: its title and amount, its line, when it was deleted and its window (or the
    /// refusal under it); under them Restore where the core offers it and History.</summary>
    private Grid Row(TrashedEntry row, PotTrashShown s, long trash)
    {
        var e = row.entry;
        var id = e.row.id;
        var title = e.row.title ?? Words.PotTransfer();
        var busy = s.busy == id;
        var card = new Grid
        {
            ColumnSpacing = 12,
            RowSpacing = 8,
            Padding = new Thickness(12, 8, 12, 8),
            IsHitTestVisible = !busy,
            Opacity = busy ? 0.5 : 1,
            CornerRadius = new CornerRadius(4),
            Background = (Brush)Application.Current.Resources["CardBackgroundFillColorDefaultBrush"],
        };
        AutomationProperties.SetAutomationId(card, $"pot-trash-row:{id}");
        card.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        card.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        card.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        card.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var text = new StackPanel();
        text.Children.Add(new TextBlock { Text = title, TextTrimming = TextTrimming.CharacterEllipsis });
        var caption = (Style)Application.Current.Resources["CaptionTextBlockStyle"];
        var line = Said.Line(e.line);
        if (line.Length > 0) text.Children.Add(new TextBlock { Text = line, TextWrapping = TextWrapping.Wrap, Style = caption });
        var said = s.errorRow == id && s.error is { } error ? Said.Notice(error) : PotTrashText.Dates(row);
        if (said.Length > 0)
        {
            var under = new TextBlock { Text = said, TextWrapping = TextWrapping.Wrap, Style = caption };
            if (s.errorRow == id && s.error is not null) under.Foreground = (Brush)Application.Current.Resources["SystemFillColorCriticalBrush"];
            else under.Foreground = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"];
            AutomationProperties.SetAutomationId(under, $"pot-trash-said:{id}");
            text.Children.Add(under);
        }
        card.Children.Add(text);
        if (e.amountText is { } amount)
        {
            var money = new TextBlock { Text = amount, VerticalAlignment = VerticalAlignment.Top };
            Grid.SetColumn(money, 1);
            card.Children.Add(money);
        }
        // the actions under the text, not beside it (as the space's trash, #1431: beside, German's buttons squeezed the name)
        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
        if (row.restorable)
        {
            var restore = new Button { Content = Words.TrashRestore(), IsEnabled = s.busy is null };
            AutomationProperties.SetAutomationId(restore, $"pot-trash-restore:{id}");
            restore.Click += async (_, _) =>
            {
                try
                {
                    var (answer, _) = await Core.CallAsync(new Call.PotTrashRestore { trash = trash, entry = id });
                    Log.Write($"pot trash restore: {answer.GetType().Name}");
                }
                catch (Exception ex)
                {
                    Log.Write($"PotTrash.Restore failed ({ex.GetType().Name})");
                }
            };
            actions.Children.Add(restore);
        }
        var history = new Button { Content = Words.HistoryShow() };
        AutomationProperties.SetAutomationId(history, $"pot-trash-history:{id}");
        var (amountText, expired) = (e.amountText, PotTrashText.Expired(row));
        history.Click += (_, _) =>
        {
            // the trash steps aside for the entry's history (one ContentDialog at a time) and comes back after it
            _next = () => EntryHistoryDialog.Open(_window, _pot, id, title, amountText, _say, expired);
            _dialog?.Hide();
        };
        actions.Children.Add(history);
        Grid.SetRow(actions, 1);
        Grid.SetColumnSpan(actions, 2);
        card.Children.Add(actions);
        return card;
    }
}
