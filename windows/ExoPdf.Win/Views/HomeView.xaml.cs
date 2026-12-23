using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using ExoPdf.Data;
using ExoPdf.UI;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Storage.Pickers;

namespace ExoPdf.Views;

public sealed partial class HomeView : UserControl
{
    public MainWindow Host { get; set; } = null!;

    private enum Section { Home, Files, Tools, Starred, Settings }
    private Section _section = Section.Home;
    private string _sort = "opened";
    private bool _sortDesc = true;
    private string? _place;

    private readonly (Section S, string Label, string Glyph)[] _nav =
    [
        (Section.Home, "Home", Ph.HouseSimple),
        (Section.Files, "Files", Ph.FolderSimple),
        (Section.Tools, "Tools", Ph.Wrench),
        (Section.Starred, "Starred", Ph.Star),
        (Section.Settings, "Settings", Ph.GearSix),
    ];

    public HomeView()
    {
        InitializeComponent();
        ActualThemeChanged += (_, _) => Refresh();
        Store.Changed += () => { if (Visibility == Visibility.Visible) Refresh(); };
        AboutVersion.Text = $"ExoPdf for Windows, version {App.Version}, public beta";
    }

    public void Refresh()
    {
        BuildNav();
        HomePage.Visibility = _section == Section.Home ? Visibility.Visible : Visibility.Collapsed;
        ListPage.Visibility = _section is Section.Files or Section.Starred ? Visibility.Visible : Visibility.Collapsed;
        ToolsPage.Visibility = _section == Section.Tools ? Visibility.Visible : Visibility.Collapsed;
        SettingsPage.Visibility = _section == Section.Settings ? Visibility.Visible : Visibility.Collapsed;
        switch (_section)
        {
            case Section.Home: BuildHome(); break;
            case Section.Starred: BuildStarred(); break;
            case Section.Files: BuildFiles(); break;
            case Section.Tools: BuildTools(); break;
            case Section.Settings: BuildSettings(); break;
        }
    }

    private Brush B(string key) => Theme.Brush(this, key);

    // ---------- Navigation ----------

    private void BuildNav()
    {
        NavTop.Children.Clear();
        NavBottom.Children.Clear();
        foreach (var (s, label, glyph) in _nav)
            (s == Section.Settings ? NavBottom : NavTop).Children.Add(NavItem(s, label, glyph));
    }

    private Button NavItem(Section s, string label, string glyph)
    {
        bool on = s == _section;
        var grid = new Grid();
        grid.Children.Add(new Border
        {
            Width = 3, CornerRadius = new CornerRadius(2), Margin = new Thickness(0, 11, 0, 11),
            HorizontalAlignment = HorizontalAlignment.Left,
            Background = (Brush)Application.Current.Resources["Cobalt"],
            Visibility = on ? Visibility.Visible : Visibility.Collapsed,
        });
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12, Padding = new Thickness(12, 0, 12, 0), VerticalAlignment = VerticalAlignment.Center };
        row.Children.Add(Theme.Icon(glyph, 19, on ? "PhFill" : "Ph"));
        row.Children.Add(new TextBlock { Text = label, FontSize = 14, FontWeight = on ? FontWeights.SemiBold : FontWeights.Normal, VerticalAlignment = VerticalAlignment.Center });
        grid.Children.Add(row);
        var b = new Button
        {
            Style = (Style)Application.Current.Resources["Plain"],
            Height = 38, HorizontalAlignment = HorizontalAlignment.Stretch,
            Background = on ? B("Hover") : new SolidColorBrush(Microsoft.UI.Colors.Transparent),
            Foreground = B(on ? "Text" : "Text2"),
            Content = grid,
        };
        b.Click += (_, _) => { _section = s; Refresh(); };
        return b;
    }

    private void OnOpen(object sender, RoutedEventArgs e) => _ = Host.PickAndOpen();

    // ---------- Home ----------

    private void BuildHome()
    {
        var recents = Store.State.Recents;
        var last = recents.FirstOrDefault();
        bool any = last != null;
        Resume.Visibility = RecentSection.Visibility = DropLine.Visibility = any ? Visibility.Visible : Visibility.Collapsed;
        EmptyState.Visibility = any ? Visibility.Collapsed : Visibility.Visible;
        if (last != null)
        {
            ResumeTitle.Text = Path.GetFileNameWithoutExtension(last.Name);
            ResumeMeta.Text = $"Page {last.LastPage + 1} of {last.Pages}, opened {Fmt.When(last.Opened).ToLowerInvariant()}";
            ResumeThumb.Source = Bitmaps.Load(Store.ThumbPath(last.Path));
        }
        BuildQuick();
        RecentTable.Children.Clear();
        if (any) FillRecentTable(RecentTable, Sorted(recents).Take(12), "Nothing here yet.");
    }

    private void OnResume(object sender, RoutedEventArgs e)
    {
        var last = Store.State.Recents.FirstOrDefault();
        if (last != null) _ = Host.OpenPath(last.Path);
    }

    private void BuildQuick()
    {
        Quick.Children.Clear();
        Quick.ColumnDefinitions.Clear();
        (string Label, string Sub, string Glyph, Action Go)[] items =
        [
            ("Open", "Ctrl O", Ph.FolderOpen, () => _ = Host.PickAndOpen()),
            ("New blank", "Ctrl N", Ph.FilePlus, () => _ = Host.Tools.Run("new")),
            ("Merge", "Join PDFs", Ph.ArrowsMerge, () => _ = Host.Tools.Run("merge")),
            ("Images to PDF", "JPG, PNG, HEIC", Ph.Images, () => _ = Host.Tools.Run("images")),
            ("PDF to Word", "Editable .docx", Ph.FileDoc, () => _ = Host.Tools.Run("word")),
            ("Read scans", "Offline OCR", Ph.Scan, () => _ = Host.Tools.Run("ocr")),
        ];
        for (int i = 0; i < items.Length; i++)
        {
            Quick.ColumnDefinitions.Add(new ColumnDefinition());
            var (label, sub, glyph, go) = items[i];
            var ic = new Border
            {
                Width = 36, Height = 36, CornerRadius = new CornerRadius(10),
                Background = B(i == 0 ? "Chip" : "Soft"),
                Child = new FontIcon { Glyph = glyph, FontFamily = Theme.Font("Ph"), FontSize = 19, Foreground = B(i == 0 ? "OnChip" : "Accent") },
            };
            var text = new StackPanel { Spacing = 2 };
            text.Children.Add(new TextBlock { Text = label, FontSize = 13.5, FontWeight = FontWeights.SemiBold, Foreground = B("Text"), TextTrimming = TextTrimming.CharacterEllipsis });
            text.Children.Add(new TextBlock { Text = sub, FontSize = 12, Foreground = B("Mist"), TextTrimming = TextTrimming.CharacterEllipsis });
            var stack = new StackPanel { Spacing = 12, Padding = new Thickness(14) };
            stack.Children.Add(ic);
            stack.Children.Add(text);
            var b = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                Background = B("Card"), CornerRadius = new CornerRadius(12),
                BorderBrush = B("Line"),
                BorderThickness = ActualTheme == ElementTheme.Dark ? new Thickness(1) : new Thickness(0, 0, 0, 1),
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Content = stack,
            };
            b.Click += (_, _) => go();
            Grid.SetColumn(b, i);
            Quick.Children.Add(b);
        }
    }


    // ---------- Recent table ----------

    private IEnumerable<Recent> Sorted(IEnumerable<Recent> rs)
    {
        Func<Recent, object> key = _sort switch
        {
            "name" => r => r.Name.ToLowerInvariant(),
            "pages" => r => r.Pages,
            "size" => r => r.Size,
            _ => r => r.Opened,
        };
        return _sortDesc ? rs.OrderByDescending(key) : rs.OrderBy(key);
    }

    private static readonly GridLength[] Cols = [new(1, GridUnitType.Star), new(80), new(96), new(160), new(44)];

    private Grid RowGrid()
    {
        var g = new Grid { ColumnSpacing = 0 };
        foreach (var c in Cols) g.ColumnDefinitions.Add(new ColumnDefinition { Width = c });
        return g;
    }

    private void FillRecentTable(StackPanel table, IEnumerable<Recent> rows, string empty)
    {
        table.Children.Clear();
        var head = RowGrid();
        head.BorderBrush = B("Line");
        head.BorderThickness = new Thickness(0, 0, 0, 1);
        (string Key, string Label)[] heads = [("name", "Name"), ("pages", "Pages"), ("size", "Size"), ("opened", "Opened")];
        for (int i = 0; i < heads.Length; i++)
        {
            var (key, label) = heads[i];
            var hp = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
            hp.Children.Add(new TextBlock { Text = label, FontSize = 12.5, FontWeight = FontWeights.SemiBold });
            if (_sort == key) hp.Children.Add(Theme.Icon(_sortDesc ? Ph.CaretDown : "", 11));
            var hb = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                Foreground = B(_sort == key ? "Text2" : "Mist"),
                Padding = new Thickness(12, 0, 12, 8), HorizontalAlignment = HorizontalAlignment.Left,
                CornerRadius = new CornerRadius(6),
                Content = hp,
            };
            hb.Click += (_, _) =>
            {
                if (_sort == key) _sortDesc = !_sortDesc;
                else { _sort = key; _sortDesc = key is "opened" or "size" or "pages"; }
                Refresh();
            };
            Grid.SetColumn(hb, i);
            head.Children.Add(hb);
        }
        table.Children.Add(head);

        int n = 0;
        foreach (var r in rows) { table.Children.Add(RecentRow(r)); n++; }
        if (n == 0)
            table.Children.Add(new TextBlock { Text = empty, Foreground = B("Mist"), FontSize = 13.5, Margin = new Thickness(12, 18, 12, 0) });
    }

    private UIElement MiniThumb(string path)
    {
        var img = Bitmaps.Load(Store.ThumbPath(path));
        return new Border
        {
            Width = 26, Height = 34, Background = new SolidColorBrush(Microsoft.UI.Colors.White),
            CornerRadius = new CornerRadius(2), BorderBrush = new SolidColorBrush(Windows.UI.Color.FromArgb(255, 0xDC, 0xE1, 0xEA)), BorderThickness = new Thickness(1),
            Child = img == null ? null : new Image { Source = img, Stretch = Stretch.UniformToFill, VerticalAlignment = VerticalAlignment.Top },
        };
    }

    private Button RecentRow(Recent r)
    {
        var g = RowGrid();
        var name = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12, Padding = new Thickness(12, 0, 12, 0) };
        name.Children.Add(MiniThumb(r.Path));
        name.Children.Add(new TextBlock { Text = r.Name, FontWeight = FontWeights.SemiBold, Foreground = B("Text"), VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis });
        g.Children.Add(name);
        AddCell(g, 1, r.Pages.ToString());
        AddCell(g, 2, Fmt.Size(r.Size));
        AddCell(g, 3, Fmt.When(r.Opened));

        var star = new Button
        {
            Style = (Style)Application.Current.Resources["Plain"],
            Width = 30, Height = 30, HorizontalAlignment = HorizontalAlignment.Center,
            Content = new FontIcon
            {
                Glyph = Ph.Star, FontSize = 16,
                FontFamily = Theme.Font(r.Starred ? "PhFill" : "Ph"),
                Foreground = r.Starred ? (Brush)Application.Current.Resources["Marker"] : B("Mist"),
            },
            Opacity = r.Starred ? 1 : 0.55,
        };
        ToolTipService.SetToolTip(star, r.Starred ? "Remove star" : "Star");
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(star, (r.Starred ? "Remove star from " : "Star ") + r.Name);
        star.Click += (_, _) => { r.Starred = !r.Starred; Store.Save(); };
        Grid.SetColumn(star, 4);
        g.Children.Add(star);

        var b = new Button
        {
            Style = (Style)Application.Current.Resources["Plain"],
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Padding = new Thickness(0, 9, 0, 9), CornerRadius = new CornerRadius(0),
            BorderBrush = B("Line"), BorderThickness = new Thickness(0, 0, 0, 1),
            Foreground = B("Text2"), FontSize = 13.5,
            Content = g,
        };
        ToolTipService.SetToolTip(b, r.Path);
        b.Click += (_, _) => _ = Host.OpenPath(r.Path);
        b.ContextFlyout = RecentMenu(r);
        return b;
    }

    private static void AddCell(Grid g, int col, string text)
    {
        var t = new TextBlock { Text = text, Padding = new Thickness(12, 0, 12, 0), VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis };
        Grid.SetColumn(t, col);
        g.Children.Add(t);
    }

    private MenuFlyout RecentMenu(Recent r)
    {
        var m = new MenuFlyout();
        void Item(string text, string glyph, Action a)
        {
            var it = new MenuFlyoutItem { Text = text, Icon = Theme.Icon(glyph, 16) };
            it.Click += (_, _) => a();
            m.Items.Add(it);
        }
        Item("Open", Ph.FolderOpen, () => _ = Host.OpenPath(r.Path));
        Item("Show in folder", Ph.ArrowSquareOut, () => ShowInFolder(r.Path));
        Item(r.Starred ? "Remove star" : "Star", Ph.Star, () => { r.Starred = !r.Starred; Store.Save(); });
        m.Items.Add(new MenuFlyoutSeparator());
        Item("Remove from list", Ph.X, () => Store.Forget(r));
        return m;
    }

    public static void ShowInFolder(string path)
    {
        try { Process.Start("explorer.exe", $"/select,\"{path}\""); } catch { }
    }

    // ---------- Starred ----------

    private void BuildStarred()
    {
        ListTitle.Text = "Starred";
        ListLead.Text = "Files you've starred. Star a file from the star at the end of its row.";
        Places.Children.Clear();
        FillRecentTable(ListTable, Sorted(Store.State.Recents.Where(r => r.Starred)), "No starred files yet.");
    }

    // ---------- Files ----------

    private void BuildFiles()
    {
        ListTitle.Text = "Files";
        ListLead.Text = "PDFs in your usual folders and the folders you've opened files from.";
        var places = new List<(string Label, string Path)>
        {
            ("Desktop", Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory)),
            ("Documents", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments)),
            ("Downloads", Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads")),
        };
        foreach (var dir in Store.State.Recents.Select(r => Path.GetDirectoryName(r.Path)).OfType<string>()
                     .Distinct(StringComparer.OrdinalIgnoreCase).Take(8))
        {
            if (!places.Any(p => string.Equals(p.Path, dir, StringComparison.OrdinalIgnoreCase)))
                places.Add((Path.GetFileName(dir.TrimEnd('\\')) is { Length: > 0 } n ? n : dir, dir));
        }
        if (_place != null && !places.Any(p => p.Path == _place)) places.Add((Path.GetFileName(_place), _place));
        _place ??= places[0].Path;

        Places.Children.Clear();
        foreach (var (label, path) in places)
        {
            bool on = string.Equals(path, _place, StringComparison.OrdinalIgnoreCase);
            var chip = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                Height = 34, Padding = new Thickness(14, 0, 14, 0), CornerRadius = new CornerRadius(17),
                Background = on ? B("Chip") : B("Card"),
                Foreground = on ? B("OnChip") : B("Text2"),
                BorderBrush = B("Line"), BorderThickness = new Thickness(on ? 0 : 1),
                Content = new TextBlock { Text = label, FontSize = 13, FontWeight = FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center },
            };
            ToolTipService.SetToolTip(chip, path);
            chip.Click += (_, _) => { _place = path; Refresh(); };
            Places.Children.Add(chip);
        }
        var pick = new Button
        {
            Style = (Style)Application.Current.Resources["Plain"],
            Height = 34, Padding = new Thickness(12, 0, 14, 0), CornerRadius = new CornerRadius(17),
            Foreground = B("Accent"),
        };
        var pp = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
        pp.Children.Add(Theme.Icon(Ph.Plus, 14));
        pp.Children.Add(new TextBlock { Text = "Choose folder", FontSize = 13, FontWeight = FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center });
        pick.Content = pp;
        pick.Click += async (_, _) =>
        {
            var fp = new FolderPicker();
            fp.FileTypeFilter.Add("*");
            WinRT.Interop.InitializeWithWindow.Initialize(fp, Host.Hwnd);
            var f = await fp.PickSingleFolderAsync();
            if (f != null) { _place = f.Path; Refresh(); }
        };
        Places.Children.Add(pick);

        ListTable.Children.Clear();
        List<FileInfo> files;
        try
        {
            files = new DirectoryInfo(_place).EnumerateFiles("*.pdf").OrderByDescending(f => f.LastWriteTime).Take(400).ToList();
        }
        catch
        {
            ListTable.Children.Add(new TextBlock { Text = "This folder can't be read.", Foreground = B("Mist"), Margin = new Thickness(12, 18, 12, 0) });
            return;
        }

        var head = RowGrid();
        head.BorderBrush = B("Line");
        head.BorderThickness = new Thickness(0, 0, 0, 1);
        AddHead(head, 0, "Name"); AddHead(head, 2, "Size"); AddHead(head, 3, "Modified");
        ListTable.Children.Add(head);
        if (files.Count == 0)
            ListTable.Children.Add(new TextBlock { Text = "No PDFs in this folder.", Foreground = B("Mist"), FontSize = 13.5, Margin = new Thickness(12, 18, 12, 0) });
        foreach (var f in files)
        {
            var g = RowGrid();
            var name = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12, Padding = new Thickness(12, 0, 12, 0) };
            name.Children.Add(MiniThumb(f.FullName));
            name.Children.Add(new TextBlock { Text = f.Name, FontWeight = FontWeights.SemiBold, Foreground = B("Text"), VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis });
            g.Children.Add(name);
            AddCell(g, 2, Fmt.Size(f.Length));
            AddCell(g, 3, Fmt.When(f.LastWriteTime));
            var b = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Padding = new Thickness(0, 9, 0, 9), CornerRadius = new CornerRadius(0),
                BorderBrush = B("Line"), BorderThickness = new Thickness(0, 0, 0, 1),
                Foreground = B("Text2"), FontSize = 13.5, Content = g,
            };
            var path = f.FullName;
            b.Click += (_, _) => _ = Host.OpenPath(path);
            ListTable.Children.Add(b);
        }
    }

    private void AddHead(Grid g, int col, string text)
    {
        var t = new TextBlock { Text = text, FontSize = 12.5, FontWeight = FontWeights.SemiBold, Foreground = B("Mist"), Padding = new Thickness(12, 0, 12, 8) };
        Grid.SetColumn(t, col);
        g.Children.Add(t);
    }

    // ---------- Tools ----------

    private void BuildTools()
    {
        ToolsStack.Children.Clear();
        ToolsStack.Children.Add(new TextBlock { Text = "Tools", FontSize = 24, FontWeight = FontWeights.Bold, Foreground = B("Text"), CharacterSpacing = -20 });
        ToolsStack.Children.Add(new TextBlock
        {
            Text = "Pick a file from any folder. Tools that make a new file save a copy and leave the original as it is. Tools that change a document open it in the editor, where Undo works.",
            FontSize = 13.5, Foreground = B("Text2"), TextWrapping = TextWrapping.Wrap, MaxWidth = 680, HorizontalAlignment = HorizontalAlignment.Left,
        });
        (string Group, (string Label, string Glyph, string Key)[] Items)[] groups =
        [
            ("Convert", [("PDF to Word", Ph.FileDoc, "word"), ("PDF to Excel", Ph.FileXls, "excel"), ("Office to PDF", Ph.FilePpt, "office"), ("Images to PDF", Ph.Images, "images"), ("eBook or comic to PDF", Ph.BookOpen, "book"), ("PDF to images", Ph.Image, "toimages"), ("PDF to text", Ph.FileText, "text"), ("New blank", Ph.FilePlus, "new")]),
            ("Organise", [("Merge", Ph.ArrowsMerge, "merge"), ("Split", Ph.Scissors, "split"), ("Compress", Ph.ArrowsInSimple, "compress"), ("Pages", Ph.SquaresFour, "pages"), ("Interleave", Ph.Shuffle, "interleave"), ("Resize pages", Ph.Resize, "resize"),
                ("Crop pages", Ph.Crop, "crop"), ("Header and footer", Ph.Rows, "headerfooter"), ("Page numbers", Ph.ListNumbers, "numbers"), ("Bates numbering", Ph.Hash, "bates"), ("Watermark", Ph.Stamp, "watermark"), ("Background", Ph.PaintBucket, "background")]),
            ("Protect", [("Redact", Ph.Rectangle, "redact"), ("Password and limits", Ph.Lock, "password"), ("Strip metadata", Ph.Info, "strip"), ("Flatten", Ph.Stack, "flatten"), ("Repair", Ph.Wrench, "repair")]),
            ("Text, comments and forms", [("Edit text", Ph.TextT, "edit"), ("Find and replace", Ph.MagnifyingGlass, "find"), ("Read scanned text", Ph.Scan, "ocr"), ("Bookmarks", Ph.BookmarkSimple, "bookmarks"), ("Links", Ph.Link, "link"), ("Annotate", Ph.Highlighter, "annotate"),
                ("Stamps", Ph.SealCheck, "stamp"), ("Comments list", Ph.ChatCircleText, "comments"), ("Fill form", Ph.PencilSimple, "fill"), ("Create a form", Ph.Textbox, "forms"), ("Sign", Ph.Signature, "sign")]),
        ];
        foreach (var (group, items) in groups)
        {
            var sec = new StackPanel { Spacing = 10 };
            sec.Children.Add(new TextBlock { Text = group, FontSize = 16, FontWeight = FontWeights.Bold, Foreground = B("Text") });
            var wrap = new Grid { ColumnSpacing = 12, RowSpacing = 12 };
            for (int i = 0; i < 6; i++) wrap.ColumnDefinitions.Add(new ColumnDefinition());
            for (int r = 0; r < (items.Length + 5) / 6; r++) wrap.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            for (int i = 0; i < items.Length; i++)
            {
                var (label, glyph, key) = items[i];
                var st = new StackPanel { Spacing = 12, Padding = new Thickness(14) };
                st.Children.Add(new Border
                {
                    Width = 36, Height = 36, CornerRadius = new CornerRadius(10), Background = B("Soft"), HorizontalAlignment = HorizontalAlignment.Left,
                    Child = new FontIcon { Glyph = glyph, FontFamily = Theme.Font("Ph"), FontSize = 19, Foreground = B("Accent") },
                });
                st.Children.Add(new TextBlock { Text = label, FontSize = 13.5, FontWeight = FontWeights.SemiBold, Foreground = B("Text") });
                var b = new Button
                {
                    Style = (Style)Application.Current.Resources["Plain"],
                    Background = B("Card"), CornerRadius = new CornerRadius(12), BorderBrush = B("Line"),
                    BorderThickness = ActualTheme == ElementTheme.Dark ? new Thickness(1) : new Thickness(0, 0, 0, 1),
                    HorizontalAlignment = HorizontalAlignment.Stretch, Content = st,
                };
                b.Click += (_, _) => _ = Host.Tools.Run(key);
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(b, label);
                Grid.SetColumn(b, i % 6);
                Grid.SetRow(b, i / 6);
                wrap.Children.Add(b);
            }
            sec.Children.Add(wrap);
            ToolsStack.Children.Add(sec);
        }
    }

    // ---------- Settings ----------

    private void BuildSettings()
    {
        Appearance.Children.Clear();
        (string Key, string Label, string Glyph)[] opts = [("system", "System", Ph.Desktop), ("light", "Light", Ph.Sun), ("dark", "Dark", Ph.Moon)];
        foreach (var (key, label, glyph) in opts)
        {
            bool on = Store.State.Appearance == key;
            var st = new StackPanel { Spacing = 10, Padding = new Thickness(16, 14, 16, 14), Width = 150 };
            st.Children.Add(new FontIcon { Glyph = glyph, FontFamily = Theme.Font(on ? "PhFill" : "Ph"), FontSize = 22, Foreground = on ? B("Accent") : B("Text2"), HorizontalAlignment = HorizontalAlignment.Left });
            st.Children.Add(new TextBlock { Text = label, FontSize = 14, FontWeight = FontWeights.SemiBold, Foreground = B("Text") });
            var b = new Button
            {
                Style = (Style)Application.Current.Resources["Plain"],
                Background = B("Card"), CornerRadius = new CornerRadius(12),
                BorderBrush = on ? (Brush)Application.Current.Resources["Cobalt"] : B("Line"),
                BorderThickness = new Thickness(on ? 2 : 1),
                Content = st,
            };
            b.Click += (_, _) =>
            {
                Store.State.Appearance = key;
                Store.Save();
                Host.ApplyAppearance();
                Refresh();
            };
            Appearance.Children.Add(b);
        }
        ClearRecents.IsEnabled = Store.State.Recents.Count > 0;
    }

    private void OnClearRecents(object sender, RoutedEventArgs e)
    {
        foreach (var r in Store.State.Recents.ToList()) Store.Forget(r);
    }
}
