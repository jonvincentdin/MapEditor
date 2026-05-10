import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.util.Stack;
import java.io.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;

public class TileMapEditor extends JFrame {
    // --- ADJUSTABLE SETTINGS ---
    private int SCROLL_SPEED = 25;
    private final double ZOOM_SENSITIVITY = 1.1;
    private final int BASE_TILE_SIZE = 40;
    private boolean showGrid = true;
    // ---------------------------

    private enum Tool { PENCIL, ERASER, BUCKET, SELECT, PREFAB_STAMP, EYEDROP, SPAWN_SETTER }
    private enum LayerType { BACKGROUND, DECORATION, BUILDING, INTERACTIVE }

    private Tool currentTool = Tool.PENCIL;
    private int rows, cols;
    private Point spawnPoint = new Point(0, 0);
    private File assetRoot;

    // --- Save/Load state ---
    private File currentProjectFolder = null;

    private ArrayList<Layer> layers = new ArrayList<>();
    private int activeLayerIndex = 0;

    private int selectedTileIndex = -1;
    private Rectangle selectionRect = null;
    private int[][] clipboard = null;
    private Map<String, TileData> clipboardMetadata = new HashMap<>();
    private boolean isDraggingSelection = false;
    private Point dragOffset = new Point();
    private boolean isPasting = false;

    private ArrayList<Prefab> prefabs = new ArrayList<>();
    private Prefab selectedPrefab = null;

    private DefaultListModel<Prefab> filteredPrefabModel = new DefaultListModel<>();
    private JList<Prefab> prefabUI;
    private JLabel currentPrefabTypeLabel;

    private JPanel tilePalette;
    private MapCanvas mapCanvas;
    private JScrollPane canvasScroll;

    private JTextArea matrixArea;
    private JTextArea interactiveFileArea;

    private double zoomFactor = 1.0;
    private JList<Layer> layerListUI;
    private DefaultListModel<Layer> layerListModel;

    private Stack<int[][][]> undoStack = new Stack<>();
    private Stack<int[][][]> redoStack = new Stack<>();

    private JTextField tileSearchField;
    private int paletteColumns = 3;

    private Point panStartPoint = null;
    private Point panStartScroll = null;
    private boolean spaceHeld = false;

    private ArrayList<MapDocument> documents = new ArrayList<>();
    private int activeDocumentIndex = 0;
    private JPanel tabBar;

    private JLabel statusBar;

    private static java.util.List<String> masterTeleporterLinks = new ArrayList<>(Arrays.asList("MARKET", "WORLD", "<Add New...>"));
    private static java.util.List<String> masterTeleporterNames = new ArrayList<>(Arrays.asList("ENTRANCE", "EXIT", "<Add New...>"));

    private static final String[] BRAINROT_CHOICES = {
            "TUNG TUNG TUNG SAHUR",
            "TRALALERO TRALALA",
            "BOMBARDINO CROCODILO",
            "LIRILI LARILA",
            "BRR BRR PATAPIM",
            "BONECA AMBALABU",
            "UDIN DIN DIN DIN DUN",
            "CAPUCCINO ASSASSINO"
    };

    // =====================================================================
    // FORMAT (one line per tile in the .txt [METADATA] section):
    //
    // NPC / Trainer / Gym roles:
    //   name|role|folderId|x|y|brainrots|inventory|rotcoins|dialogues
    //   where brainrots  = semicolon-joined "NAME:level" entries (may be empty)
    //         inventory  = semicolon-joined item names         (may be empty)
    //         rotcoins   = integer
    //         dialogues  = semicolon-joined strings            (may be empty)
    //
    // Teleporter:
    //   name|role|folderId|x|y|specificLink~linkName~direction|dialogues
    //
    // Backpack:
    //   name|role|folderId|x|y|item1;item2;...|dialogues
    //
    // Other (plain NPC, MarketNPC, …):
    //   name|role|folderId|x|y||dialogues
    // =====================================================================

    private static class TileData {
        String name, role;
        int x, y;
        ArrayList<String> dialogues = new ArrayList<>();
        String specificLink = "", linkName = "", direction = "DOWN";
        ArrayList<String> items = new ArrayList<>();

        ArrayList<String> brainrots = new ArrayList<>();
        ArrayList<String> inventory = new ArrayList<>();
        int rotcoins = 0;
        String gymType = "";

        TileData(String name, String role, int x, int y, String dialoguesRaw) {
            this.name = name; this.role = role; this.x = x; this.y = y;
            if (dialoguesRaw != null && !dialoguesRaw.isEmpty())
                this.dialogues = new ArrayList<>(Arrays.asList(dialoguesRaw.split(";")));
        }

        TileData copy() {
            TileData c = new TileData(name, role, x, y, "");
            c.dialogues = new ArrayList<>(this.dialogues);
            c.specificLink = this.specificLink; c.linkName = this.linkName; c.direction = this.direction;
            c.items = new ArrayList<>(this.items);
            c.brainrots = new ArrayList<>(this.brainrots);
            c.inventory = new ArrayList<>(this.inventory);
            c.rotcoins = this.rotcoins;
            c.gymType = this.gymType;
            return c;
        }

        /** Serialize to one line. */
        String serialize(int folderId) {
            StringBuilder sb = new StringBuilder();
            sb.append(name).append('|').append(role).append('|').append(folderId)
                    .append('|').append(x).append('|').append(y).append('|');

            if ("Teleporter".equals(role)) {
                sb.append(specificLink).append('~').append(linkName).append('~').append(direction);
                sb.append('|');
            } else if ("Backpack".equals(role)) {
                sb.append(String.join(";", items));
                sb.append('|');
            } else if (isCombatRole(role)) {
                // GymLeader inserts a `type` field before brainrots
                if ("GymLeader".equals(role)) {
                    sb.append(gymType).append('|');
                }
                sb.append(String.join(";", brainrots)).append('|');
                sb.append(String.join(";", inventory)).append('|');
                sb.append(rotcoins).append('|');
            } else {
                sb.append('|'); // empty extra field
            }

            sb.append(String.join(";", dialogues));
            return sb.toString();
        }

        /** Deserialize from one saved line. */
        static TileData deserialize(String line) {
            // split without limit so trailing empty strings are preserved
            String[] p = line.split("\\|", -1);
            if (p.length < 6) return null;

            String name    = p[0];
            String role    = p[1];
            // p[2] = folderId  (ignored on load – recomputed from tile value)
            int tx, ty;
            try {
                tx = Integer.parseInt(p[3].trim());
                ty = Integer.parseInt(p[4].trim());
            } catch (NumberFormatException e) { return null; }

            TileData td = new TileData(name, role, tx, ty, "");

            if ("Teleporter".equals(role)) {
                // p[5] = specificLink~linkName~direction
                // p[6] = dialogues
                String[] links = p[5].split("~", -1);
                if (links.length >= 1) td.specificLink = links[0];
                if (links.length >= 2) td.linkName     = links[1];
                if (links.length >= 3) td.direction    = links[2];
                if (p.length >= 7 && !p[6].isEmpty())
                    td.dialogues.addAll(Arrays.asList(p[6].split(";")));

            } else if ("Backpack".equals(role)) {
                // p[5] = items   p[6] = dialogues
                if (!p[5].isEmpty())
                    td.items.addAll(Arrays.asList(p[5].split(";")));
                if (p.length >= 7 && !p[6].isEmpty())
                    td.dialogues.addAll(Arrays.asList(p[6].split(";")));

            } else if (isCombatRole(role)) {
                // GymLeader: p[5]=type, then brainrots|inventory|rotcoins|dialogues
                // others:    p[5]=brainrots, p[6]=inventory, p[7]=rotcoins, p[8]=dialogues
                int base = 5;
                if ("GymLeader".equals(role)) {
                    td.gymType = p[5];
                    base = 6;
                }
                if (p.length > base && !p[base].isEmpty())
                    td.brainrots.addAll(Arrays.asList(p[base].split(";")));
                if (p.length > base + 1 && !p[base + 1].isEmpty())
                    td.inventory.addAll(Arrays.asList(p[base + 1].split(";")));
                if (p.length > base + 2 && !p[base + 2].isEmpty()) {
                    try { td.rotcoins = Integer.parseInt(p[base + 2].trim()); } catch (NumberFormatException ignored) {}
                }
                if (p.length > base + 3 && !p[base + 3].isEmpty())
                    td.dialogues.addAll(Arrays.asList(p[base + 3].split(";")));

            } else {
                // generic: p[5] = empty extra, p[6] = dialogues
                if (p.length >= 7 && !p[6].isEmpty())
                    td.dialogues.addAll(Arrays.asList(p[6].split(";")));
            }

            return td;
        }

        static boolean isCombatRole(String role) {
            return role != null && (role.contains("Trainer") || role.contains("Gym"));
        }
    }

    private static class Layer {
        String name;
        LayerType type;
        int[][] data;
        boolean visible;
        ArrayList<ImageIcon> tiles;
        Map<String, TileData> interactiveMetadata = new LinkedHashMap<>();

        Layer(String name, LayerType type, int r, int c) {
            this.name = name; this.type = type;
            this.data = new int[r][c]; this.visible = true;
            this.tiles = new ArrayList<>();
        }

        @Override public String toString() { return name + " [" + type + "]" + (visible ? "" : " (Hidden)"); }
    }

    private static class Prefab {
        String name; int[][] data; LayerType type;
        Prefab(String name, int[][] data, LayerType type) { this.name = name; this.data = data; this.type = type; }
        @Override public String toString() { return name; }
    }

    private static class MapDocument {
        String title = "Untitled";
        int rows, cols;
        Point spawnPoint = new Point(0, 0);
        File currentProjectFolder = null;
        ArrayList<Layer> layers = new ArrayList<>();
        int activeLayerIndex = 0;
        int selectedTileIndex = -1;
        Rectangle selectionRect = null;
        int[][] clipboard = null;
        boolean isDraggingSelection = false;
        Point dragOffset = new Point();
        boolean isPasting = false;
        double zoomFactor = 1.0;
        Stack<int[][][]> undoStack = new Stack<>();
        Stack<int[][][]> redoStack = new Stack<>();
    }

    public TileMapEditor() {
        assetRoot = new File("src/assets");
        if (!assetRoot.exists() || !assetRoot.isDirectory()) {
            JOptionPane.showMessageDialog(null, "Asset folder not found at: " + assetRoot.getAbsolutePath());
            System.exit(0);
        }
        if (!showSetupDialog()) System.exit(0);
        initializeUI();
        setupKeyBindings();
        loadAllAssets();
        loadExistingPrefabs();
        refreshPaletteUI();
        updateFileTabs();
        saveCurrentToDocument();
        updateTabBar();
    }

    private boolean showSetupDialog() {
        String[] options = {"Create New Map", "Load Existing Map"};
        int choice = JOptionPane.showOptionDialog(null, "How would you like to start?",
                "Startup Options", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (choice == 1) return loadMapFromFolder();
        if (choice == 0) {
            JTextField rowField = new JTextField("20", 5), colField = new JTextField("20", 5);
            JPanel panel = new JPanel();
            panel.add(new JLabel("Rows:")); panel.add(rowField);
            panel.add(new JLabel("Cols:")); panel.add(colField);
            if (JOptionPane.showConfirmDialog(null, panel, "Dimensions", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                try { rows = Integer.parseInt(rowField.getText()); cols = Integer.parseInt(colField.getText()); }
                catch (Exception e) { rows = 20; cols = 20; }
                layers.add(new Layer("Background", LayerType.BACKGROUND, rows, cols));
                layers.add(new Layer("Decoration", LayerType.DECORATION, rows, cols));
                layers.add(new Layer("Building", LayerType.BUILDING, rows, cols));
                layers.add(new Layer("Interactive", LayerType.INTERACTIVE, rows, cols));
                return true;
            }
        }
        return false;
    }

    private void initializeUI() {
        setTitle("Tile Map Editor");
        setSize(1500, 950);
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        JPanel paletteContainer = new JPanel(new BorderLayout(0, 4));
        paletteContainer.setBorder(BorderFactory.createTitledBorder("Tiles"));

        JPanel searchRow = new JPanel(new BorderLayout(4, 0));
        tileSearchField = new JTextField();
        tileSearchField.setToolTipText("Filter tiles by index...");
        tileSearchField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { refreshPaletteUI(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { refreshPaletteUI(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { refreshPaletteUI(); }
        });
        JLabel searchIcon = new JLabel("🔍");
        searchRow.add(searchIcon, BorderLayout.WEST);
        searchRow.add(tileSearchField, BorderLayout.CENTER);

        SpinnerNumberModel colModel = new SpinnerNumberModel(3, 1, 8, 1);
        JSpinner colSpinner = new JSpinner(colModel);
        colSpinner.setPreferredSize(new Dimension(55, 24));
        colSpinner.setToolTipText("Palette columns");
        colSpinner.addChangeListener(e -> { paletteColumns = (int) colSpinner.getValue(); refreshPaletteUI(); });
        JPanel colRow = new JPanel(new BorderLayout(4, 0));
        colRow.add(new JLabel("Cols:"), BorderLayout.WEST);
        colRow.add(colSpinner, BorderLayout.CENTER);
        JPanel searchControls = new JPanel(new GridLayout(2, 1, 0, 2));
        searchControls.add(searchRow);
        searchControls.add(colRow);

        tilePalette = new JPanel();
        JScrollPane paletteScroll = new JScrollPane(tilePalette);
        paletteScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

        paletteContainer.add(searchControls, BorderLayout.NORTH);
        paletteContainer.add(paletteScroll, BorderLayout.CENTER);

        prefabUI = new JList<>(filteredPrefabModel);
        prefabUI.setCellRenderer(new PrefabRenderer());
        prefabUI.addListSelectionListener(e -> {
            selectedPrefab = prefabUI.getSelectedValue();
            if (selectedPrefab != null) { currentTool = Tool.PREFAB_STAMP; isPasting = false; selectionRect = null; selectedTileIndex = -1; }
        });
        currentPrefabTypeLabel = new JLabel("Prefabs (Select a layer)");
        JPanel prefabPanel = new JPanel(new BorderLayout());
        prefabPanel.add(currentPrefabTypeLabel, BorderLayout.NORTH);
        prefabPanel.add(new JScrollPane(prefabUI), BorderLayout.CENTER);
        JPanel prefabControls = new JPanel(new GridLayout(1, 2));
        JButton savePrefBtn = new JButton("Save Select"), delPrefBtn = new JButton("Delete");
        savePrefBtn.addActionListener(e -> createPrefabFromSelection());
        delPrefBtn.addActionListener(e -> deleteSelectedPrefab());
        prefabControls.add(savePrefBtn); prefabControls.add(delPrefBtn);
        prefabPanel.add(prefabControls, BorderLayout.SOUTH);

        JSplitPane leftSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, paletteContainer, prefabPanel);
        leftSplit.setDividerLocation(450);

        JPanel toolPicker = new JPanel(new GridLayout(3, 2, 2, 2));
        JButton pencilBtn = new JButton("✏ Pencil (B)"), eraserBtn = new JButton("⌫ Eraser (E)"),
                bucketBtn = new JButton("🪣 Bucket (G)"), selectBtn = new JButton("⬚ Select (R)"),
                eyedropBtn = new JButton("💧 Eyedrop (I)"), spawnBtn = new JButton("★ Set Spawn");
        pencilBtn.addActionListener(e -> { currentTool = Tool.PENCIL; isPasting = false; updateStatus(); });
        eraserBtn.addActionListener(e -> { currentTool = Tool.ERASER; isPasting = false; updateStatus(); });
        bucketBtn.addActionListener(e -> { currentTool = Tool.BUCKET; isPasting = false; updateStatus(); });
        selectBtn.addActionListener(e -> { currentTool = Tool.SELECT; selectionRect = null; isPasting = false; updateStatus(); });
        eyedropBtn.addActionListener(e -> { currentTool = Tool.EYEDROP; isPasting = false; updateStatus(); });
        spawnBtn.addActionListener(e -> { currentTool = Tool.SPAWN_SETTER; isPasting = false; updateStatus(); });
        toolPicker.add(pencilBtn); toolPicker.add(eraserBtn); toolPicker.add(bucketBtn);
        toolPicker.add(selectBtn); toolPicker.add(eyedropBtn); toolPicker.add(spawnBtn);

        JPanel leftContainer = new JPanel(new BorderLayout());
        leftContainer.add(toolPicker, BorderLayout.NORTH);
        leftContainer.add(leftSplit, BorderLayout.CENTER);

        JTabbedPane mainTabs = new JTabbedPane();
        JPanel layerPanel = new JPanel(new BorderLayout());
        layerListModel = new DefaultListModel<>();
        for (Layer l : layers) layerListModel.addElement(l);
        layerListUI = new JList<>(layerListModel);
        layerListUI.setSelectedIndex(0);
        layerListUI.addListSelectionListener(e -> {
            int idx = layerListUI.getSelectedIndex();
            if (idx != -1) { activeLayerIndex = idx; refreshPaletteUI(); updateFileTabs(); filterPrefabsByLayer(); }
        });
        JPanel layerActionButtons = new JPanel(new GridLayout(2, 3, 2, 2));
        JButton addLayer = new JButton("+"), delLayer = new JButton("−"), renLayer = new JButton("Ren"),
                moveUp = new JButton("↑"), moveDown = new JButton("↓"), toggleVis = new JButton("👁");
        addLayer.addActionListener(e -> addNewLayer()); delLayer.addActionListener(e -> deleteLayer());
        renLayer.addActionListener(e -> renameLayer()); moveUp.addActionListener(e -> moveLayer(-1));
        moveDown.addActionListener(e -> moveLayer(1));
        toggleVis.addActionListener(e -> {
            if (activeLayerIndex != -1) { layers.get(activeLayerIndex).visible = !layers.get(activeLayerIndex).visible; layerListUI.repaint(); mapCanvas.repaint(); }
        });
        layerActionButtons.add(addLayer); layerActionButtons.add(delLayer); layerActionButtons.add(renLayer);
        layerActionButtons.add(moveUp); layerActionButtons.add(moveDown); layerActionButtons.add(toggleVis);
        layerPanel.add(new JScrollPane(layerListUI), BorderLayout.CENTER);
        layerPanel.add(layerActionButtons, BorderLayout.SOUTH);

        JTabbedPane fileTabs = new JTabbedPane();
        matrixArea = new JTextArea(); matrixArea.setEditable(false); matrixArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        interactiveFileArea = new JTextArea(); interactiveFileArea.setEditable(false); interactiveFileArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        fileTabs.addTab("Matrix", new JScrollPane(matrixArea));
        fileTabs.addTab("Interactive File", new JScrollPane(interactiveFileArea));

        mainTabs.addTab("Layers", layerPanel);
        mainTabs.addTab("File", fileTabs);
        mainTabs.addTab("Shortcuts", createShortcutTab());

        mapCanvas = new MapCanvas();
        JPanel centeringPanel = new JPanel(new GridBagLayout());
        centeringPanel.setBackground(new Color(30, 30, 30));
        centeringPanel.add(mapCanvas);
        canvasScroll = new JScrollPane(centeringPanel);
        canvasScroll.getVerticalScrollBar().setUnitIncrement(SCROLL_SPEED);
        canvasScroll.getHorizontalScrollBar().setUnitIncrement(SCROLL_SPEED);

        tabBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        tabBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.GRAY));
        JPanel canvasWithTabs = new JPanel(new BorderLayout());
        canvasWithTabs.add(tabBar, BorderLayout.NORTH);
        canvasWithTabs.add(canvasScroll, BorderLayout.CENTER);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftContainer, canvasWithTabs);
        mainSplit.setDividerLocation(260);
        JSplitPane finalSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, mainSplit, mainTabs);
        finalSplit.setDividerLocation(1100);
        add(finalSplit, BorderLayout.CENTER);

        JPanel toolBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        JCheckBox gridCheck = new JCheckBox("Grid", true);
        gridCheck.addActionListener(e -> { showGrid = gridCheck.isSelected(); mapCanvas.repaint(); });

        JButton saveBtn = new JButton("💾 Save");
        JButton saveAsBtn = new JButton("Save As...");
        JButton loadBtn = new JButton("📂 Load");
        JButton screenshotBtn = new JButton("📸 Screenshot");

        saveBtn.setToolTipText("Save to current project folder (Ctrl+S)");
        saveAsBtn.setToolTipText("Save to a new folder");
        loadBtn.setToolTipText("Load an existing project folder");
        screenshotBtn.setToolTipText("Capture full map as an image");

        saveBtn.addActionListener(e -> saveMap());
        saveAsBtn.addActionListener(e -> saveMapAs());
        screenshotBtn.addActionListener(e -> captureCanvasScreenshot());
        loadBtn.addActionListener(e -> {
            saveCurrentToDocument();
            if (loadMapFromFolder()) {
                undoStack = new Stack<>(); redoStack = new Stack<>();
                MapDocument newDoc = new MapDocument();
                documents.add(newDoc);
                activeDocumentIndex = documents.size() - 1;
                saveCurrentToDocument();
                layerListModel.clear();
                for (Layer l : layers) layerListModel.addElement(l);
                if (!layers.isEmpty()) {
                    activeLayerIndex = 0;
                    layerListUI.setSelectedIndex(0);
                }
                loadAllAssets();
                loadExistingPrefabs();
                refreshPaletteUI();
                filterPrefabsByLayer();
                updateFileTabs();
                mapCanvas.updatePreferredSize();
                mapCanvas.revalidate();
                mapCanvas.repaint();
                updateTitle();
                updateStatus();
                updateTabBar();
            }
        });

        JButton zoomInBtn = new JButton("+");
        JButton zoomOutBtn = new JButton("−");
        JButton zoomResetBtn = new JButton("100%");
        zoomInBtn.addActionListener(e -> adjustZoom(ZOOM_SENSITIVITY));
        zoomOutBtn.addActionListener(e -> adjustZoom(1.0 / ZOOM_SENSITIVITY));
        zoomResetBtn.addActionListener(e -> { zoomFactor = 1.0; mapCanvas.updatePreferredSize(); mapCanvas.revalidate(); mapCanvas.repaint(); });

        JButton resizeBtn = new JButton("⬜ Resize");
        resizeBtn.setToolTipText("Resize the canvas dimensions");
        resizeBtn.addActionListener(e -> resizeCanvas());

        toolBar.add(saveBtn); toolBar.add(saveAsBtn); toolBar.add(loadBtn);
        toolBar.add(screenshotBtn); toolBar.add(resizeBtn);
        toolBar.add(new JSeparator(SwingConstants.VERTICAL));
        toolBar.add(gridCheck);
        toolBar.add(new JSeparator(SwingConstants.VERTICAL));
        toolBar.add(new JLabel("Zoom:"));
        toolBar.add(zoomOutBtn); toolBar.add(zoomResetBtn); toolBar.add(zoomInBtn);
        add(toolBar, BorderLayout.NORTH);

        statusBar = new JLabel(" Ready  |  Tile: none  |  Tool: PENCIL  |  Zoom: 100%  |  Middle-mouse or Space+drag to pan");
        statusBar.setBorder(new EmptyBorder(2, 8, 2, 8));
        statusBar.setFont(new Font("Monospaced", Font.PLAIN, 11));
        add(statusBar, BorderLayout.SOUTH);

        updateTitle();
        setLocationRelativeTo(null);
        setVisible(true);
    }

    private void saveMap() {
        if (currentProjectFolder == null) {
            saveMapAs();
        } else {
            doSave(currentProjectFolder);
        }
    }

    private void saveMapAs() {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("Save Project To Folder...");
        if (currentProjectFolder != null) fc.setCurrentDirectory(currentProjectFolder.getParentFile());
        if (fc.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            currentProjectFolder = fc.getSelectedFile();
            doSave(currentProjectFolder);
        }
    }

    private void doSave(File folder) {
        if (!folder.exists()) folder.mkdirs();
        try {
            PrintWriter m = new PrintWriter(new FileWriter(new File(folder, "project_config.txt")));
            m.println(layers.size() + "," + rows + "," + cols + "," + spawnPoint.x + "," + spawnPoint.y);
            for (Layer l : layers) {
                m.println(l.name + ":" + l.type);
                PrintWriter o = new PrintWriter(new FileWriter(new File(folder, l.name + ".txt")));
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++) o.print(l.data[r][c] + (c == cols - 1 ? "" : ","));
                    o.println();
                }
                o.println("[METADATA]");
                for (TileData td : l.interactiveMetadata.values()) {
                    int folderId = getFolderId(l.data[td.y][td.x]);
                    o.println(td.serialize(folderId));
                }
                o.close();
            }
            m.close();
            updateTitle();
            statusBar.setText(" Saved to: " + folder.getAbsolutePath());
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "Error saving: " + e.getMessage(), "Save Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void captureCanvasScreenshot() {
        int ts = (int)(BASE_TILE_SIZE * zoomFactor);
        int width = cols * ts;
        int height = rows * ts;

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();

        g.setColor(new Color(25, 25, 25));
        g.fillRect(0, 0, width, height);

        for (Layer l : layers) {
            if (!l.visible) continue;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    int t = l.data[r][c] - 1;
                    if (t >= 0 && t < l.tiles.size()) {
                        g.drawImage(l.tiles.get(t).getImage(), c * ts, r * ts, ts, ts, null);
                    }
                }
            }
        }

        g.setColor(Color.RED);
        g.drawOval(spawnPoint.x * ts, spawnPoint.y * ts, ts, ts);
        g.fillOval(spawnPoint.x * ts + ts / 4, spawnPoint.y * ts + ts / 4, ts / 2, ts / 2);

        if (showGrid) {
            g.setColor(new Color(255, 255, 255, 20));
            for (int i = 0; i <= cols; i++) g.drawLine(i * ts, 0, i * ts, rows * ts);
            for (int i = 0; i <= rows; i++) g.drawLine(0, i * ts, cols * ts, i * ts);
        }

        g.dispose();

        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Save Screenshot As...");
        if (currentProjectFolder != null) fc.setCurrentDirectory(currentProjectFolder);
        fc.setSelectedFile(new File("map_screenshot.png"));

        if (fc.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            try {
                ImageIO.write(image, "PNG", fc.getSelectedFile());
                JOptionPane.showMessageDialog(this, "Screenshot saved successfully!");
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, "Failed to save screenshot: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private boolean loadMapFromFolder() {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("Open Project Folder...");
        if (currentProjectFolder != null) fc.setCurrentDirectory(currentProjectFolder.getParentFile());
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return false;

        File folder = fc.getSelectedFile();
        File configFile = new File(folder, "project_config.txt");
        if (!configFile.exists()) {
            JOptionPane.showMessageDialog(this, "No project_config.txt found in that folder.", "Load Error", JOptionPane.ERROR_MESSAGE);
            return false;
        }

        try (BufferedReader br = new BufferedReader(new FileReader(configFile))) {
            String headerLine = br.readLine();
            if (headerLine == null) return false;
            String[] h = headerLine.split(",");
            int layerCount = Integer.parseInt(h[0]);
            rows = Integer.parseInt(h[1]);
            cols = Integer.parseInt(h[2]);
            if (h.length >= 5) spawnPoint.setLocation(Integer.parseInt(h[3]), Integer.parseInt(h[4]));

            layers.clear();
            for (int i = 0; i < layerCount; i++) {
                String line = br.readLine();
                if (line == null) continue;
                String[] info = line.split(":", 2);
                Layer nl = new Layer(info[0], LayerType.valueOf(info[1].trim()), rows, cols);

                File df = new File(folder, nl.name + ".txt");
                if (df.exists()) {
                    try (BufferedReader dr = new BufferedReader(new FileReader(df))) {
                        // Read grid data rows
                        for (int r = 0; r < rows; r++) {
                            String dataLine = dr.readLine();
                            if (dataLine == null) break;
                            if (dataLine.equals("[METADATA]")) break;
                            String[] v = dataLine.split(",");
                            for (int c = 0; c < cols && c < v.length; c++)
                                nl.data[r][c] = Integer.parseInt(v[c].trim());
                        }

                        // Read metadata lines
                        String dline;
                        while ((dline = dr.readLine()) != null) {
                            if (dline.equals("[METADATA]") || dline.trim().isEmpty()) continue;
                            TileData td = TileData.deserialize(dline);
                            if (td != null) {
                                nl.interactiveMetadata.put(td.x + "," + td.y, td);
                            }
                        }
                    }
                }
                layers.add(nl);
            }

            currentProjectFolder = folder;
            return true;

        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "Error loading project:\n" + e.getMessage(), "Load Error", JOptionPane.ERROR_MESSAGE);
            e.printStackTrace();
            return false;
        }
    }

    private void updateTitle() {
        String name = currentProjectFolder != null ? " — " + currentProjectFolder.getName() : " — Unsaved Project";
        setTitle("Tile Map Editor" + name);
    }

    private void updateStatus() {
        String tile = selectedTileIndex >= 0 ? "Tile #" + (selectedTileIndex + 1) : "none";
        String zoom = String.format("%.0f%%", zoomFactor * 100);
        statusBar.setText(String.format(" Tool: %-14s | Selected: %-10s | Zoom: %-6s | Middle-mouse or Space+drag to pan", currentTool, tile, zoom));
    }

    private void adjustZoom(double factor) {
        zoomFactor = Math.max(0.1, Math.min(4.0, zoomFactor * factor));
        mapCanvas.updatePreferredSize();
        mapCanvas.revalidate();
        mapCanvas.repaint();
        updateStatus();
    }

    private int getFolderId(int tileValue) {
        if (tileValue >= 1 && tileValue <= 5) return 1;
        if (tileValue >= 6 && tileValue <= 10) return 2;
        if (tileValue >= 11 && tileValue <= 15) return 3;
        if (tileValue >= 16 && tileValue <= 20) return 4;
        if (tileValue >= 21 && tileValue <= 25) return 5;
        return tileValue;
    }

    private void showInteractivePopup(int x, int y) {
        Layer currentLayer = layers.get(activeLayerIndex);
        TileData existing = currentLayer.interactiveMetadata.get(x + "," + y);

        JDialog dialog = new JDialog(this, "Interactive Tile Data (" + x + "," + y + ")", true);
        dialog.setLayout(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL; gbc.insets = new Insets(5, 5, 5, 5);

        JTextField nField = new JTextField(existing != null ? existing.name : "", 15);
        String[] roleOptions = {"TrainerNPC", "MarketNPC", "NPC", "GymLeader", "GymMaster", "Backpack", "Teleporter"};
        JComboBox<String> rCombo = new JComboBox<>(roleOptions);
        if (existing != null) rCombo.setSelectedItem(existing.role);

        JPanel dialoguePanel = new JPanel(new BorderLayout());
        JTextArea dArea = new JTextArea(existing != null ? String.join("\n", existing.dialogues) : "", 5, 20);
        dialoguePanel.add(new JLabel("Dialogues (one per line):"), BorderLayout.NORTH);
        dialoguePanel.add(new JScrollPane(dArea), BorderLayout.CENTER);

        JPanel telePanel = new JPanel(new GridBagLayout());
        GridBagConstraints tgbc = new GridBagConstraints();
        tgbc.fill = GridBagConstraints.HORIZONTAL; tgbc.insets = new Insets(5, 5, 5, 5);
        DefaultComboBoxModel<String> linkWorldModel = new DefaultComboBoxModel<>(masterTeleporterLinks.toArray(new String[0]));
        DefaultComboBoxModel<String> linkNameModel = new DefaultComboBoxModel<>(masterTeleporterNames.toArray(new String[0]));
        JComboBox<String> linkWorldCombo = new JComboBox<>(linkWorldModel);
        JComboBox<String> linkNameCombo = new JComboBox<>(linkNameModel);
        JComboBox<String> dirCombo = new JComboBox<>(new String[]{"UP", "DOWN", "LEFT", "RIGHT"});
        if (existing != null && "Teleporter".equals(existing.role)) {
            linkWorldCombo.setSelectedItem(existing.specificLink);
            linkNameCombo.setSelectedItem(existing.linkName);
            dirCombo.setSelectedItem(existing.direction);
        }
        ActionListener decoupledAction = e -> {
            JComboBox<String> source = (JComboBox<String>) e.getSource();
            String selected = (String) source.getSelectedItem();
            if ("<Add New...>".equals(selected)) {
                String newVal = JOptionPane.showInputDialog("Enter new name:");
                if (newVal != null && !newVal.trim().isEmpty()) {
                    String formatted = newVal.toUpperCase();
                    if (source == linkNameCombo) { masterTeleporterNames.add(masterTeleporterNames.size()-1, formatted); linkNameModel.insertElementAt(formatted, linkNameModel.getSize()-1); source.setSelectedItem(formatted); }
                    else { masterTeleporterLinks.add(masterTeleporterLinks.size()-1, formatted); linkWorldModel.insertElementAt(formatted, linkWorldModel.getSize()-1); source.setSelectedItem(formatted); }
                } else source.setSelectedIndex(0);
            }
        };
        linkWorldCombo.addActionListener(decoupledAction);
        linkNameCombo.addActionListener(decoupledAction);
        tgbc.gridx=0; tgbc.gridy=0; telePanel.add(new JLabel("Link:"), tgbc);
        tgbc.gridx=1; telePanel.add(linkWorldCombo, tgbc);
        tgbc.gridx=2; telePanel.add(new JLabel("Link Name:"), tgbc);
        tgbc.gridx=3; telePanel.add(linkNameCombo, tgbc);
        tgbc.gridx=0; tgbc.gridy=1; telePanel.add(new JLabel("Direction:"), tgbc);
        tgbc.gridx=1; telePanel.add(dirCombo, tgbc);

        JPanel backpackPanel = new JPanel(new BorderLayout());
        DefaultListModel<String> itemModel = new DefaultListModel<>();
        if (existing != null && "Backpack".equals(existing.role)) for (String item : existing.items) itemModel.addElement(item);
        JList<String> itemList = new JList<>(itemModel);
        JButton addItemBtn = new JButton("Add Item"), removeItemBtn = new JButton("Remove");
        addItemBtn.addActionListener(e -> { String item = JOptionPane.showInputDialog("Enter item name:"); if (item!=null && !item.isEmpty()) itemModel.addElement(item); });
        removeItemBtn.addActionListener(e -> { if (itemList.getSelectedIndex()!=-1) itemModel.remove(itemList.getSelectedIndex()); });
        JPanel itemBtns = new JPanel(); itemBtns.add(addItemBtn); itemBtns.add(removeItemBtn);
        backpackPanel.add(new JLabel("Items:"), BorderLayout.NORTH);
        backpackPanel.add(new JScrollPane(itemList), BorderLayout.CENTER);
        backpackPanel.add(itemBtns, BorderLayout.SOUTH);

        JPanel combatPanel = new JPanel(new BorderLayout());
        DefaultListModel<String> brainrotModel = new DefaultListModel<>();
        DefaultListModel<String> inventoryModel = new DefaultListModel<>();
        JTextField coinField = new JTextField(existing != null ? String.valueOf(existing.rotcoins) : "0", 5);
        JTextField gymTypeField = new JTextField(existing != null ? existing.gymType : "", 8);

        if (existing != null && TileData.isCombatRole(existing.role)) {
            for (String br : existing.brainrots) brainrotModel.addElement(br);
            for (String inv : existing.inventory) inventoryModel.addElement(inv);
        }

        JList<String> brList = new JList<>(brainrotModel);
        JList<String> invList = new JList<>(inventoryModel);

        JButton addBr = new JButton("+ BR"), remBr = new JButton("- BR");
        addBr.addActionListener(e -> {
            JComboBox<String> brSelect = new JComboBox<>(BRAINROT_CHOICES);
            JTextField lvlSelect = new JTextField("1", 5);
            JPanel brPanel = new JPanel();
            brPanel.add(new JLabel("Brainrot:")); brPanel.add(brSelect);
            brPanel.add(new JLabel("Level:")); brPanel.add(lvlSelect);

            if (JOptionPane.showConfirmDialog(dialog, brPanel, "Add Brainrot", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                String name = (String) brSelect.getSelectedItem();
                String lvl = lvlSelect.getText().trim();
                if (name != null && !lvl.isEmpty()) brainrotModel.addElement(name + ":" + lvl);
            }
        });
        remBr.addActionListener(e -> { if(brList.getSelectedIndex()!=-1) brainrotModel.remove(brList.getSelectedIndex()); });

        JButton addInv = new JButton("+ Inv"), remInv = new JButton("- Inv");
        addInv.addActionListener(e -> {
            String item = JOptionPane.showInputDialog("Inventory Item:");
            if (item != null) inventoryModel.addElement(item);
        });
        remInv.addActionListener(e -> { if(invList.getSelectedIndex()!=-1) inventoryModel.remove(invList.getSelectedIndex()); });

        JPanel cbRow1 = new JPanel(new GridLayout(1, 2));
        cbRow1.add(new JScrollPane(brList)); cbRow1.add(new JScrollPane(invList));
        JPanel cbRow2 = new JPanel();
        cbRow2.add(addBr); cbRow2.add(remBr); cbRow2.add(addInv); cbRow2.add(remInv);
        cbRow2.add(new JLabel("Rotcoins:")); cbRow2.add(coinField);
        JLabel gymTypeLabel = new JLabel("Gym Type:");
        cbRow2.add(gymTypeLabel); cbRow2.add(gymTypeField);
        Runnable updateGymTypeVisibility = () -> {
            boolean isGym = "GymLeader".equals(rCombo.getSelectedItem());
            gymTypeLabel.setVisible(isGym);
            gymTypeField.setVisible(isGym);
        };
        updateGymTypeVisibility.run();
        rCombo.addActionListener(e -> updateGymTypeVisibility.run());

        combatPanel.add(new JLabel("Brainrots (Left) | Inventory (Right)"), BorderLayout.NORTH);
        combatPanel.add(cbRow1, BorderLayout.CENTER);
        combatPanel.add(cbRow2, BorderLayout.SOUTH);

        JPanel roleSpecificSwitcher = new JPanel(new CardLayout());
        roleSpecificSwitcher.add(new JPanel(), "NONE");
        roleSpecificSwitcher.add(telePanel, "TELEPORTER");
        roleSpecificSwitcher.add(backpackPanel, "BACKPACK");
        roleSpecificSwitcher.add(combatPanel, "COMBAT");

        rCombo.addActionListener(e -> {
            CardLayout cl = (CardLayout) roleSpecificSwitcher.getLayout();
            String selectedRole = (String) rCombo.getSelectedItem();
            if ("Teleporter".equals(selectedRole)) cl.show(roleSpecificSwitcher, "TELEPORTER");
            else if ("Backpack".equals(selectedRole)) cl.show(roleSpecificSwitcher, "BACKPACK");
            else if (TileData.isCombatRole(selectedRole)) cl.show(roleSpecificSwitcher, "COMBAT");
            else cl.show(roleSpecificSwitcher, "NONE");
            dialog.pack();
        });
        CardLayout cl = (CardLayout) roleSpecificSwitcher.getLayout();
        String initRole = (String) rCombo.getSelectedItem();
        if ("Teleporter".equals(initRole)) cl.show(roleSpecificSwitcher, "TELEPORTER");
        else if ("Backpack".equals(initRole)) cl.show(roleSpecificSwitcher, "BACKPACK");
        else if (TileData.isCombatRole(initRole)) cl.show(roleSpecificSwitcher, "COMBAT");

        gbc.gridx=0; gbc.gridy=0; dialog.add(new JLabel("Name:"), gbc);
        gbc.gridx=1; dialog.add(nField, gbc);
        gbc.gridx=0; gbc.gridy=1; dialog.add(new JLabel("Role:"), gbc);
        gbc.gridx=1; dialog.add(rCombo, gbc);
        gbc.gridx=0; gbc.gridy=2; gbc.gridwidth=2; dialog.add(dialoguePanel, gbc);
        gbc.gridy=3; dialog.add(roleSpecificSwitcher, gbc);
        JButton saveBtn = new JButton("Save Data");
        gbc.gridy=4; dialog.add(saveBtn, gbc);
        saveBtn.addActionListener(e -> {
            TileData td = new TileData(nField.getText(), (String)rCombo.getSelectedItem(), x, y,
                    dArea.getText().trim().replace("\n", ";"));
            if ("Teleporter".equals(td.role)) {
                td.specificLink=(String)linkWorldCombo.getSelectedItem();
                td.linkName=(String)linkNameCombo.getSelectedItem();
                td.direction=(String)dirCombo.getSelectedItem();
            }
            if ("Backpack".equals(td.role))
                for (int i=0; i<itemModel.size(); i++) td.items.add(itemModel.get(i));
            if (TileData.isCombatRole(td.role)) {
                for (int i=0; i<brainrotModel.size(); i++) td.brainrots.add(brainrotModel.get(i));
                for (int i=0; i<inventoryModel.size(); i++) td.inventory.add(inventoryModel.get(i));
                try { td.rotcoins = Integer.parseInt(coinField.getText()); } catch(Exception ignored) {}
                if ("GymLeader".equals(td.role)) td.gymType = gymTypeField.getText().trim();
            }
            currentLayer.interactiveMetadata.put(x+","+y, td);
            updateFileTabs(); dialog.dispose();
        });
        dialog.pack(); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
    }

    private void updateFileTabs() {
        if (activeLayerIndex < 0 || activeLayerIndex >= layers.size()) return;
        StringBuilder matrixSb = new StringBuilder();
        Layer currentLayer = layers.get(activeLayerIndex);
        matrixSb.append("--- SPAWN POINT: ").append(spawnPoint.x).append(",").append(spawnPoint.y).append(" ---\n");
        matrixSb.append("--- LAYER: ").append(currentLayer.name).append(" ---\n");
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) matrixSb.append(String.format("%02d ", currentLayer.data[r][c]));
            matrixSb.append("\n");
        }
        matrixArea.setText(matrixSb.toString());

        StringBuilder interactiveSb = new StringBuilder();
        for (Layer l : layers) {
            if (l.interactiveMetadata.isEmpty()) continue;
            interactiveSb.append("// Layer: ").append(l.name).append("\n");
            for (TileData td : l.interactiveMetadata.values()) {
                int folderId = getFolderId(l.data[td.y][td.x]);
                interactiveSb.append(td.serialize(folderId)).append("\n");
            }
            interactiveSb.append("\n");
        }
        interactiveFileArea.setText(interactiveSb.toString());
    }

    private class MapCanvas extends JPanel {
        private Point mousePos = new Point();
        private Point startPoint;

        public MapCanvas() {
            updatePreferredSize();
            setFocusable(true);

            MouseAdapter ma = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();

                    if (SwingUtilities.isMiddleMouseButton(e)) {
                        panStartPoint = e.getLocationOnScreen();
                        panStartScroll = new Point(canvasScroll.getHorizontalScrollBar().getValue(),
                                canvasScroll.getVerticalScrollBar().getValue());
                        setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                        return;
                    }
                    if (spaceHeld) {
                        panStartPoint = e.getLocationOnScreen();
                        panStartScroll = new Point(canvasScroll.getHorizontalScrollBar().getValue(),
                                canvasScroll.getVerticalScrollBar().getValue());
                        setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                        return;
                    }

                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (r < 0 || r >= rows || c < 0 || c >= cols) return;

                    if (currentTool == Tool.SPAWN_SETTER) {
                        spawnPoint.setLocation(c, r); updateFileTabs(); repaint(); return;
                    }
                    Layer currentLayer = layers.get(activeLayerIndex);
                    if (currentLayer.type == LayerType.INTERACTIVE && currentLayer.data[r][c] > 0 && SwingUtilities.isLeftMouseButton(e))
                        showInteractivePopup(c, r);

                    if (isPasting) { saveState(); placeClipboard(c, r); isPasting = false; }
                    else if (currentTool == Tool.EYEDROP) handleEyedrop(c, r);
                    else if (currentTool == Tool.SELECT) {
                        if (selectionRect != null && selectionRect.contains(c, r)) {
                            isDraggingSelection = true; dragOffset.setLocation(c - selectionRect.x, r - selectionRect.y); grabSelection();
                        } else { selectionRect = null; startPoint = new Point(c, r); }
                    } else if (currentTool == Tool.PREFAB_STAMP && selectedPrefab != null) { saveState(); stampPrefab(c, r); }
                    else handleDraw(e);

                    repaint();
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (panStartPoint != null) {
                        Point cur = e.getLocationOnScreen();
                        int dx = panStartPoint.x - cur.x;
                        int dy = panStartPoint.y - cur.y;
                        canvasScroll.getHorizontalScrollBar().setValue(panStartScroll.x + dx);
                        canvasScroll.getVerticalScrollBar().setValue(panStartScroll.y + dy);
                        return;
                    }

                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    mousePos.setLocation(e.getX(), e.getY());

                    if (currentTool == Tool.SELECT && startPoint != null && !isDraggingSelection) {
                        int cc = Math.max(0, Math.min(c, cols - 1)), rr = Math.max(0, Math.min(r, rows - 1));
                        selectionRect = new Rectangle(Math.min(startPoint.x,cc), Math.min(startPoint.y,rr), Math.abs(startPoint.x-cc)+1, Math.abs(startPoint.y-rr)+1);
                    } else if (isDraggingSelection) {
                        selectionRect.x = c - dragOffset.x; selectionRect.y = r - dragOffset.y;
                    } else if (currentTool != Tool.SELECT && currentTool != Tool.PREFAB_STAMP && currentTool != Tool.SPAWN_SETTER)
                        handleDraw(e);

                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (panStartPoint != null) {
                        panStartPoint = null; panStartScroll = null;
                        setCursor(spaceHeld ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
                        return;
                    }
                    if (isDraggingSelection) { finalizeMove(); isDraggingSelection = false; }
                    startPoint = null; updateFileTabs(); repaint();
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    mousePos.setLocation(e.getX(), e.getY());
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (r >= 0 && r < rows && c >= 0 && c < cols)
                        statusBar.setText(String.format(" Tool: %-14s | Tile: %s | Cell: (%d, %d) | Zoom: %.0f%%",
                                currentTool, selectedTileIndex >= 0 ? "#"+(selectedTileIndex+1) : "none", c, r, zoomFactor * 100));
                    repaint();
                }

                @Override
                public void mouseWheelMoved(MouseWheelEvent e) {
                    if (e.isControlDown()) {
                        adjustZoom(e.getWheelRotation() < 0 ? ZOOM_SENSITIVITY : 1.0 / ZOOM_SENSITIVITY);
                    } else if (e.isShiftDown()) {
                        JScrollBar hBar = canvasScroll.getHorizontalScrollBar();
                        hBar.setValue(hBar.getValue() + (e.getWheelRotation() * SCROLL_SPEED));
                    } else {
                        JScrollBar vBar = canvasScroll.getVerticalScrollBar();
                        vBar.setValue(vBar.getValue() + (e.getWheelRotation() * SCROLL_SPEED));
                    }
                }
            };
            addMouseListener(ma); addMouseMotionListener(ma); addMouseWheelListener(ma);

            addKeyListener(new KeyAdapter() {
                @Override public void keyPressed(KeyEvent e) {
                    if (e.getKeyCode() == KeyEvent.VK_SPACE && !spaceHeld) {
                        spaceHeld = true;
                        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    }
                }
                @Override public void keyReleased(KeyEvent e) {
                    if (e.getKeyCode() == KeyEvent.VK_SPACE) {
                        spaceHeld = false;
                        panStartPoint = null; panStartScroll = null;
                        setCursor(Cursor.getDefaultCursor());
                    }
                }
            });
        }

        private void handleDraw(MouseEvent e) {
            int ts = (int)(BASE_TILE_SIZE * zoomFactor);
            int c = e.getX() / ts, r = e.getY() / ts;
            if (r >= 0 && r < rows && c >= 0 && c < cols) {
                int[][] data = layers.get(activeLayerIndex).data;
                if (currentTool == Tool.PENCIL && selectedTileIndex != -1) {
                    if (data[r][c] != selectedTileIndex + 1) { saveState(); data[r][c] = selectedTileIndex + 1; updateFileTabs(); }
                } else if (currentTool == Tool.ERASER) {
                    if (data[r][c] != 0) { saveState(); data[r][c] = 0; layers.get(activeLayerIndex).interactiveMetadata.remove(c + "," + r); updateFileTabs(); }
                } else if (currentTool == Tool.BUCKET) {
                    saveState(); floodFill(r, c, data[r][c], selectedTileIndex + 1); updateFileTabs();
                }
            }
        }

        private void handleEyedrop(int c, int r) {
            int val = layers.get(activeLayerIndex).data[r][c];
            if (val > 0) { selectedTileIndex = val - 1; currentTool = Tool.PENCIL; refreshPaletteUI(); updateStatus(); }
        }

        public void updatePreferredSize() {
            setPreferredSize(new Dimension((int)(cols * BASE_TILE_SIZE * zoomFactor), (int)(rows * BASE_TILE_SIZE * zoomFactor)));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            int ts = (int)(BASE_TILE_SIZE * zoomFactor);
            g.setColor(new Color(25, 25, 25)); g.fillRect(0, 0, getWidth(), getHeight());

            for (Layer l : layers) {
                if (!l.visible) continue;
                for (int r = 0; r < rows; r++)
                    for (int c = 0; c < cols; c++) {
                        int t = l.data[r][c] - 1;
                        if (t >= 0 && t < l.tiles.size())
                            g.drawImage(l.tiles.get(t).getImage(), c*ts, r*ts, ts, ts, null);
                    }
            }

            g.setColor(Color.RED);
            g.drawOval(spawnPoint.x*ts, spawnPoint.y*ts, ts, ts);
            g.fillOval(spawnPoint.x*ts + ts/4, spawnPoint.y*ts + ts/4, ts/2, ts/2);

            int mouseC = mousePos.x / ts, mouseR = mousePos.y / ts;
            if (mouseC >= 0 && mouseC < cols && mouseR >= 0 && mouseR < rows) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.5f));
                if (isPasting && clipboard != null) {
                    for (int r = 0; r < clipboard.length; r++)
                        for (int c = 0; c < clipboard[0].length; c++) {
                            int t = clipboard[r][c] - 1;
                            if (t >= 0 && (mouseC+c) < cols && (mouseR+r) < rows && t < layers.get(activeLayerIndex).tiles.size())
                                g2.drawImage(layers.get(activeLayerIndex).tiles.get(t).getImage(), (mouseC+c)*ts, (mouseR+r)*ts, ts, ts, null);
                        }
                } else if (currentTool == Tool.PENCIL && selectedTileIndex != -1) {
                    Layer l = layers.get(activeLayerIndex);
                    if (selectedTileIndex < l.tiles.size())
                        g2.drawImage(l.tiles.get(selectedTileIndex).getImage(), mouseC*ts, mouseR*ts, ts, ts, null);
                } else if (currentTool == Tool.PREFAB_STAMP && selectedPrefab != null) {
                    for (int r = 0; r < selectedPrefab.data.length; r++)
                        for (int c = 0; c < selectedPrefab.data[0].length; c++) {
                            int t = selectedPrefab.data[r][c] - 1;
                            if (t >= 0 && (mouseC+c)<cols && (mouseR+r)<rows && t < layers.get(activeLayerIndex).tiles.size())
                                g2.drawImage(layers.get(activeLayerIndex).tiles.get(t).getImage(), (mouseC+c)*ts, (mouseR+r)*ts, ts, ts, null);
                        }
                } else if (currentTool == Tool.SPAWN_SETTER) {
                    g2.setColor(Color.RED); g2.drawOval(mouseC*ts, mouseR*ts, ts, ts);
                } else if (currentTool == Tool.ERASER) {
                    g2.setColor(new Color(255, 80, 80, 120)); g2.fillRect(mouseC*ts, mouseR*ts, ts, ts);
                }
                g2.dispose();

                g.setColor(new Color(255, 255, 255, 60));
                g.drawRect(mouseC*ts, mouseR*ts, ts, ts);
            }

            if (showGrid) {
                g.setColor(new Color(255, 255, 255, 20));
                for (int i = 0; i <= cols; i++) g.drawLine(i*ts, 0, i*ts, rows*ts);
                for (int i = 0; i <= rows; i++) g.drawLine(0, i*ts, cols*ts, i*ts);
            }

            if (selectionRect != null) {
                g.setColor(new Color(0, 200, 255, 40));
                g.fillRect(selectionRect.x*ts, selectionRect.y*ts, selectionRect.width*ts, selectionRect.height*ts);
                g.setColor(Color.CYAN);
                g.drawRect(selectionRect.x*ts, selectionRect.y*ts, selectionRect.width*ts, selectionRect.height*ts);
            }
        }
    }

    private void stampPrefab(int sc, int sr) {
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < selectedPrefab.data.length; r++)
            for (int c = 0; c < selectedPrefab.data[0].length; c++)
                if (sr+r < rows && sc+c < cols) data[sr+r][sc+c] = selectedPrefab.data[r][c];
    }
    private void grabSelection() {
        saveState(); Layer currentLayer = layers.get(activeLayerIndex);
        int[][] data = currentLayer.data;
        int sx = Math.max(0, selectionRect.x), sy = Math.max(0, selectionRect.y);
        int ex = Math.min(cols, selectionRect.x + selectionRect.width), ey = Math.min(rows, selectionRect.y + selectionRect.height);
        if (sx >= ex || sy >= ey) return;
        selectionRect = new Rectangle(sx, sy, ex - sx, ey - sy);
        clipboard = new int[selectionRect.height][selectionRect.width];
        clipboardMetadata.clear();
        for (int r = 0; r < selectionRect.height; r++)
            for (int c = 0; c < selectionRect.width; c++) {
                int mapX = selectionRect.x+c, mapY = selectionRect.y+r;
                clipboard[r][c] = data[mapY][mapX];
                data[mapY][mapX] = 0;
                TileData td = currentLayer.interactiveMetadata.remove(mapX + "," + mapY);
                if (td != null) clipboardMetadata.put(c + "," + r, td);
            }
    }
    private void finalizeMove() {
        Layer currentLayer = layers.get(activeLayerIndex);
        int[][] data = currentLayer.data;
        for (int r = 0; r < clipboard.length; r++)
            for (int c = 0; c < clipboard[0].length; c++) {
                int dr = selectionRect.y + r, dc = selectionRect.x + c;
                if (dr >= 0 && dr < rows && dc >= 0 && dc < cols) {
                    data[dr][dc] = clipboard[r][c];
                    TileData td = clipboardMetadata.get(c + "," + r);
                    if (td != null) {
                        td.x = dc; td.y = dr;
                        currentLayer.interactiveMetadata.put(dc + "," + dr, td);
                    }
                }
            }
        clipboard = null; clipboardMetadata.clear();
    }
    private void placeClipboard(int sc, int sr) {
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < clipboard.length; r++)
            for (int c = 0; c < clipboard[0].length; c++)
                if (sr+r < rows && sc+c < cols) data[sr+r][sc+c] = clipboard[r][c];
    }
    private void floodFill(int r, int c, int t, int rep) {
        int[][] data = layers.get(activeLayerIndex).data;
        if (t == rep || r < 0 || r >= rows || c < 0 || c >= cols || data[r][c] != t) return;
        data[r][c] = rep;
        floodFill(r+1,c,t,rep); floodFill(r-1,c,t,rep); floodFill(r,c+1,t,rep); floodFill(r,c-1,t,rep);
    }
    private void saveState() {
        int[][][] s = new int[layers.size()][rows][cols];
        for (int i = 0; i < layers.size(); i++)
            for (int r = 0; r < rows; r++) s[i][r] = Arrays.copyOf(layers.get(i).data[r], cols);
        undoStack.push(s); redoStack.clear();
    }
    private void undo() {
        if (!undoStack.isEmpty()) {
            int[][][] cur = new int[layers.size()][rows][cols];
            for (int i = 0; i < layers.size(); i++)
                for (int r = 0; r < rows; r++) cur[i][r] = Arrays.copyOf(layers.get(i).data[r], cols);
            redoStack.push(cur);
            int[][][] p = undoStack.pop();
            for (int i = 0; i < layers.size(); i++) layers.get(i).data = p[i];
            mapCanvas.repaint(); updateFileTabs();
        }
    }
    private void redo() {
        if (!redoStack.isEmpty()) {
            int[][][] cur = new int[layers.size()][rows][cols];
            for (int i = 0; i < layers.size(); i++)
                for (int r = 0; r < rows; r++) cur[i][r] = Arrays.copyOf(layers.get(i).data[r], cols);
            undoStack.push(cur);
            int[][][] n = redoStack.pop();
            for (int i = 0; i < layers.size(); i++) layers.get(i).data = n[i];
            mapCanvas.repaint(); updateFileTabs();
        }
    }

    private void loadAllAssets() {
        for (Layer l : layers) { l.tiles.clear(); loadTilesForLayer(l); }
    }
    private void loadTilesForLayer(Layer l) {
        String fn = switch (l.type) {
            case BACKGROUND -> "background_tiles";
            case DECORATION -> "decoration_tiles";
            case BUILDING -> "building_tiles";
            case INTERACTIVE -> "interactive_tiles";
        };
        File f = new File(assetRoot, fn);
        if (f.exists() && f.isDirectory()) {
            File[] imgs = f.listFiles((dir, name) -> name.toLowerCase().matches("\\d+\\.(png|jpg|gif)"));
            if (imgs != null) {
                Arrays.sort(imgs, (f1, f2) -> Integer.compare(Integer.parseInt(f1.getName().split("\\.")[0]), Integer.parseInt(f2.getName().split("\\.")[0])));
                for (File img : imgs) {
                    try { l.tiles.add(new ImageIcon(ImageIO.read(img).getScaledInstance(40, 40, Image.SCALE_SMOOTH))); }
                    catch (Exception ignored) {}
                }
            }
        }
    }

    private void refreshPaletteUI() {
        tilePalette.removeAll();
        if (activeLayerIndex < 0 || activeLayerIndex >= layers.size()) { tilePalette.revalidate(); tilePalette.repaint(); return; }
        Layer l = layers.get(activeLayerIndex);
        String filter = tileSearchField != null ? tileSearchField.getText().trim().toLowerCase() : "";

        tilePalette.setLayout(new GridLayout(0, paletteColumns, 3, 3));

        for (int i = 0; i < l.tiles.size(); i++) {
            final int idx = i;
            final String label = "#" + (i + 1);
            if (!filter.isEmpty() && !label.contains(filter)) continue;

            Image img = l.tiles.get(i).getImage();
            ImageIcon bigIcon = new ImageIcon(img.getScaledInstance(52, 52, Image.SCALE_SMOOTH));

            JToggleButton b = new JToggleButton(bigIcon);
            b.setSelected(selectedTileIndex == idx);
            b.setToolTipText("Tile " + label);
            b.setMargin(new Insets(2, 2, 2, 2));
            b.setPreferredSize(new Dimension(62, 68));
            b.setFont(new Font("Monospaced", Font.PLAIN, 9));
            b.setText(label);
            b.setVerticalTextPosition(SwingConstants.BOTTOM);
            b.setHorizontalTextPosition(SwingConstants.CENTER);

            if (selectedTileIndex == idx) {
                b.setBorder(BorderFactory.createLineBorder(new Color(0, 180, 255), 3));
                b.setBackground(new Color(0, 60, 100));
            } else {
                b.setBorder(BorderFactory.createLineBorder(Color.GRAY, 1));
            }

            b.addActionListener(e -> {
                selectedTileIndex = idx;
                currentTool = Tool.PENCIL;
                isPasting = false;
                refreshPaletteUI();
                updateStatus();
                mapCanvas.repaint();
            });
            tilePalette.add(b);
        }
        tilePalette.revalidate();
        tilePalette.repaint();
    }

    private void loadExistingPrefabs() {
        prefabs.clear();
        File pd = new File(assetRoot, "prefabs");
        if (pd.exists() && pd.isDirectory()) {
            File[] fs = pd.listFiles((dir, name) -> name.toLowerCase().endsWith(".txt"));
            if (fs != null) for (File f : fs) {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String[] head = br.readLine().split(",");
                    LayerType t = LayerType.valueOf(head[0]); int r = Integer.parseInt(head[1]), c = Integer.parseInt(head[2]);
                    int[][] d = new int[r][c];
                    for (int i = 0; i < r; i++) { String[] v = br.readLine().split(","); for (int j = 0; j < c; j++) d[i][j] = Integer.parseInt(v[j]); }
                    prefabs.add(new Prefab(f.getName().replace(".txt", ""), d, t));
                } catch (Exception ignored) {}
            }
        }
        filterPrefabsByLayer();
    }
    private void createPrefabFromSelection() {
        if (selectionRect == null) return;
        String name = JOptionPane.showInputDialog("Prefab Name:");
        if (name != null) {
            int[][] d = new int[selectionRect.height][selectionRect.width];
            for (int r = 0; r < selectionRect.height; r++) for (int c = 0; c < selectionRect.width; c++)
                d[r][c] = layers.get(activeLayerIndex).data[selectionRect.y+r][selectionRect.x+c];
            Prefab p = new Prefab(name, d, layers.get(activeLayerIndex).type);
            prefabs.add(p); savePrefabToFile(p); filterPrefabsByLayer();
        }
    }
    private void savePrefabToFile(Prefab p) {
        File pd = new File(assetRoot, "prefabs"); if (!pd.exists()) pd.mkdirs();
        try (PrintWriter out = new PrintWriter(new FileWriter(new File(pd, p.name+".txt")))) {
            out.println(p.type+","+p.data.length+","+p.data[0].length);
            for (int[] row : p.data) { for (int i = 0; i < row.length; i++) out.print(row[i]+(i==row.length-1?"":","));  out.println(); }
        } catch (Exception ignored) {}
    }
    private void deleteSelectedPrefab() { Prefab s = prefabUI.getSelectedValue(); if (s!=null) { prefabs.remove(s); new File(assetRoot,"prefabs/"+s.name+".txt").delete(); filterPrefabsByLayer(); } }
    private void filterPrefabsByLayer() {
        if (activeLayerIndex < 0 || activeLayerIndex >= layers.size()) return;
        LayerType t = layers.get(activeLayerIndex).type;
        filteredPrefabModel.clear();
        for (Prefab p : prefabs) if (p.type == t) filteredPrefabModel.addElement(p);
        currentPrefabTypeLabel.setText("Prefabs [" + t + "]");
    }

    private void setupKeyBindings() {
        InputMap im = getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = getRootPane().getActionMap();
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), "undo"); am.put("undo", new AbstractAction(){public void actionPerformed(ActionEvent e){undo();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK), "redo"); am.put("redo", new AbstractAction(){public void actionPerformed(ActionEvent e){redo();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK), "save"); am.put("save", new AbstractAction(){public void actionPerformed(ActionEvent e){saveMap();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK), "saveAs"); am.put("saveAs", new AbstractAction(){public void actionPerformed(ActionEvent e){saveMapAs();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK), "copy"); am.put("copy", new AbstractAction(){public void actionPerformed(ActionEvent e){copySelection();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_V, InputEvent.CTRL_DOWN_MASK), "paste"); am.put("paste", new AbstractAction(){public void actionPerformed(ActionEvent e){startPasting();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_B, 0), "pencil"); am.put("pencil", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.PENCIL; updateStatus();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_E, 0), "eraser"); am.put("eraser", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.ERASER; updateStatus();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_G, 0), "bucket"); am.put("bucket", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.BUCKET; updateStatus();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_R, 0), "select"); am.put("select", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.SELECT; selectionRect=null; updateStatus();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_I, 0), "eyedrop"); am.put("eyedrop", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.EYEDROP; updateStatus();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_EQUALS, InputEvent.CTRL_DOWN_MASK), "zoomin"); am.put("zoomin", new AbstractAction(){public void actionPerformed(ActionEvent e){adjustZoom(ZOOM_SENSITIVITY);}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_MINUS, InputEvent.CTRL_DOWN_MASK), "zoomout"); am.put("zoomout", new AbstractAction(){public void actionPerformed(ActionEvent e){adjustZoom(1.0/ZOOM_SENSITIVITY);}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "deletesel"); am.put("deletesel", new AbstractAction(){public void actionPerformed(ActionEvent e){deleteSelection();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_BACK_SPACE, 0), "deletesel2"); am.put("deletesel2", new AbstractAction(){public void actionPerformed(ActionEvent e){deleteSelection();}});
    }

    private void copySelection() {
        if (selectionRect != null) {
            int sx = Math.max(0, selectionRect.x), sy = Math.max(0, selectionRect.y);
            int ex = Math.min(cols, selectionRect.x + selectionRect.width), ey = Math.min(rows, selectionRect.y + selectionRect.height);
            if (sx >= ex || sy >= ey) return;
            clipboard = new int[ey - sy][ex - sx];
            for (int r = 0; r < clipboard.length; r++)
                for (int c = 0; c < clipboard[0].length; c++)
                    clipboard[r][c] = layers.get(activeLayerIndex).data[sy + r][sx + c];
        }
    }
    private void startPasting() { if (clipboard!=null) { isPasting=true; currentTool=Tool.SELECT; selectionRect=null; } }
    private void addNewLayer() {
        JTextField n = new JTextField(); JComboBox<LayerType> t = new JComboBox<>(LayerType.values());
        if (JOptionPane.showConfirmDialog(null, new Object[]{"Name:", n, "Type:", t}, "Add Layer", JOptionPane.OK_CANCEL_OPTION) == 0) {
            Layer nl = new Layer(n.getText(), (LayerType)t.getSelectedItem(), rows, cols);
            loadTilesForLayer(nl); layers.add(nl); layerListModel.addElement(nl);
        }
    }
    private void deleteLayer() { if (layers.size()>1) { layers.remove(activeLayerIndex); layerListModel.remove(activeLayerIndex); activeLayerIndex=0; layerListUI.setSelectedIndex(0); mapCanvas.repaint(); } }
    private void renameLayer() { String n=JOptionPane.showInputDialog("New Name:"); if(n!=null) { layers.get(activeLayerIndex).name=n; layerListUI.repaint(); } }
    private void moveLayer(int d) { int i=activeLayerIndex; if(i+d>=0&&i+d<layers.size()) { Collections.swap(layers,i,i+d); Layer l=layerListModel.get(i); layerListModel.set(i,layerListModel.get(i+d)); layerListModel.set(i+d,l); layerListUI.setSelectedIndex(i+d); } }

    private JPanel createShortcutTab() {
        JPanel p = new JPanel(new BorderLayout());
        Object[][] data = {
                {"Pencil", "B"}, {"Eraser", "E"}, {"Bucket", "G"},
                {"Select (Rect)", "R"}, {"Eyedrop", "I"},
                {"Save", "Ctrl+S"}, {"Save As", "Ctrl+Shift+S"},
                {"Undo", "Ctrl+Z"}, {"Redo", "Ctrl+Y"},
                {"Copy", "Ctrl+C"}, {"Paste", "Ctrl+V"},
                {"Zoom In", "Ctrl+="}, {"Zoom Out", "Ctrl+-"},
                {"Pan Canvas", "Middle-mouse drag"},
                {"Pan Canvas (alt)", "Space + drag"},
                {"H-Scroll", "Shift+Wheel"},
                {"Zoom Wheel", "Ctrl+Wheel"},
                {"Delete Selection", "Delete / Backspace"},
                {"Resize Canvas", "Toolbar button"}
        };
        p.add(new JScrollPane(new JTable(data, new String[]{"Action", "Key"})));
        return p;
    }

    private void deleteSelection() {
        if (selectionRect == null || currentTool != Tool.SELECT) return;
        saveState();
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < selectionRect.height; r++)
            for (int c = 0; c < selectionRect.width; c++) {
                int dr = selectionRect.y + r, dc = selectionRect.x + c;
                if (dr >= 0 && dr < rows && dc >= 0 && dc < cols) {
                    data[dr][dc] = 0;
                    layers.get(activeLayerIndex).interactiveMetadata.remove(dc + "," + dr);
                }
            }
        selectionRect = null;
        updateFileTabs();
        mapCanvas.repaint();
    }

    private void resizeCanvas() {
        JTextField rowField = new JTextField(String.valueOf(rows), 5);
        JTextField colField = new JTextField(String.valueOf(cols), 5);
        JPanel panel = new JPanel();
        panel.add(new JLabel("Rows:")); panel.add(rowField);
        panel.add(new JLabel("Cols:")); panel.add(colField);
        if (JOptionPane.showConfirmDialog(this, panel, "Resize Canvas", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        int newRows, newCols;
        try { newRows = Integer.parseInt(rowField.getText()); newCols = Integer.parseInt(colField.getText()); }
        catch (Exception e) { return; }
        if (newRows < 1 || newCols < 1) return;
        saveState();
        for (Layer l : layers) {
            int[][] newData = new int[newRows][newCols];
            for (int r = 0; r < Math.min(rows, newRows); r++)
                for (int c = 0; c < Math.min(cols, newCols); c++)
                    newData[r][c] = l.data[r][c];
            l.data = newData;
        }
        rows = newRows; cols = newCols;
        if (spawnPoint.x >= cols) spawnPoint.x = cols - 1;
        if (spawnPoint.y >= rows) spawnPoint.y = rows - 1;
        selectionRect = null; clipboard = null; isPasting = false;
        mapCanvas.updatePreferredSize();
        mapCanvas.revalidate();
        mapCanvas.repaint();
        updateFileTabs();
        updateStatus();
    }

    private void saveCurrentToDocument() {
        MapDocument doc;
        if (activeDocumentIndex < documents.size()) {
            doc = documents.get(activeDocumentIndex);
        } else {
            doc = new MapDocument();
            documents.add(doc);
        }
        doc.rows = rows; doc.cols = cols;
        doc.spawnPoint = new Point(spawnPoint);
        doc.currentProjectFolder = currentProjectFolder;
        doc.layers = new ArrayList<>(layers);
        doc.activeLayerIndex = activeLayerIndex;
        doc.selectedTileIndex = selectedTileIndex;
        doc.selectionRect = selectionRect;
        doc.clipboard = clipboard;
        doc.isDraggingSelection = isDraggingSelection;
        doc.dragOffset = new Point(dragOffset);
        doc.isPasting = isPasting;
        doc.zoomFactor = zoomFactor;
        doc.undoStack = new Stack<>(); doc.undoStack.addAll(undoStack);
        doc.redoStack = new Stack<>(); doc.redoStack.addAll(redoStack);
        doc.title = currentProjectFolder != null ? currentProjectFolder.getName() : "Untitled";
    }

    private void loadFromDocument(int index) {
        MapDocument doc = documents.get(index);
        rows = doc.rows; cols = doc.cols;
        spawnPoint = new Point(doc.spawnPoint);
        currentProjectFolder = doc.currentProjectFolder;
        layers = new ArrayList<>(doc.layers);
        activeLayerIndex = doc.activeLayerIndex;
        selectedTileIndex = doc.selectedTileIndex;
        selectionRect = doc.selectionRect;
        clipboard = doc.clipboard;
        isDraggingSelection = doc.isDraggingSelection;
        dragOffset = new Point(doc.dragOffset);
        isPasting = doc.isPasting;
        zoomFactor = doc.zoomFactor;
        undoStack = new Stack<>(); undoStack.addAll(doc.undoStack);
        redoStack = new Stack<>(); redoStack.addAll(doc.redoStack);
    }

    private void switchDocument(int index) {
        if (index == activeDocumentIndex) return;
        saveCurrentToDocument();
        activeDocumentIndex = index;
        loadFromDocument(index);
        layerListModel.clear();
        for (Layer l : layers) layerListModel.addElement(l);
        if (!layers.isEmpty()) layerListUI.setSelectedIndex(Math.min(activeLayerIndex, layers.size() - 1));
        loadAllAssets();
        refreshPaletteUI();
        filterPrefabsByLayer();
        updateFileTabs();
        mapCanvas.updatePreferredSize();
        mapCanvas.revalidate();
        mapCanvas.repaint();
        updateTitle();
        updateStatus();
        updateTabBar();
    }

    private void openNewTab() {
        saveCurrentToDocument();
        JTextField rowField = new JTextField("20", 5), colField = new JTextField("20", 5);
        JPanel panel = new JPanel();
        panel.add(new JLabel("Rows:")); panel.add(rowField);
        panel.add(new JLabel("Cols:")); panel.add(colField);
        if (JOptionPane.showConfirmDialog(this, panel, "New Map Dimensions", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        int newRows, newCols;
        try { newRows = Integer.parseInt(rowField.getText()); newCols = Integer.parseInt(colField.getText()); }
        catch (Exception e) { newRows = 20; newCols = 20; }
        rows = newRows; cols = newCols;
        spawnPoint = new Point(0, 0);
        currentProjectFolder = null;
        layers = new ArrayList<>();
        layers.add(new Layer("Background", LayerType.BACKGROUND, rows, cols));
        layers.add(new Layer("Decoration", LayerType.DECORATION, rows, cols));
        layers.add(new Layer("Building", LayerType.BUILDING, rows, cols));
        layers.add(new Layer("Interactive", LayerType.INTERACTIVE, rows, cols));
        activeLayerIndex = 0;
        selectedTileIndex = -1;
        selectionRect = null; clipboard = null; isPasting = false;
        isDraggingSelection = false;
        zoomFactor = 1.0;
        undoStack = new Stack<>(); redoStack = new Stack<>();
        MapDocument newDoc = new MapDocument();
        documents.add(newDoc);
        activeDocumentIndex = documents.size() - 1;
        saveCurrentToDocument();
        layerListModel.clear();
        for (Layer l : layers) layerListModel.addElement(l);
        layerListUI.setSelectedIndex(0);
        loadAllAssets();
        refreshPaletteUI();
        filterPrefabsByLayer();
        updateFileTabs();
        mapCanvas.updatePreferredSize();
        mapCanvas.revalidate();
        mapCanvas.repaint();
        updateTitle();
        updateStatus();
        updateTabBar();
    }

    private void closeTab(int index) {
        if (documents.size() <= 1) return;
        if (index == activeDocumentIndex) {
            documents.remove(index);
            if (activeDocumentIndex >= documents.size()) activeDocumentIndex = documents.size() - 1;
            loadFromDocument(activeDocumentIndex);
        } else {
            documents.remove(index);
            if (activeDocumentIndex > index) activeDocumentIndex--;
        }
        layerListModel.clear();
        for (Layer l : layers) layerListModel.addElement(l);
        if (!layers.isEmpty()) layerListUI.setSelectedIndex(Math.min(activeLayerIndex, layers.size() - 1));
        loadAllAssets();
        refreshPaletteUI();
        filterPrefabsByLayer();
        updateFileTabs();
        mapCanvas.updatePreferredSize();
        mapCanvas.revalidate();
        mapCanvas.repaint();
        updateTitle();
        updateStatus();
        updateTabBar();
    }

    private void updateTabBar() {
        tabBar.removeAll();
        for (int i = 0; i < documents.size(); i++) {
            final int idx = i;
            MapDocument doc = documents.get(idx);
            JPanel tabComponent = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
            tabComponent.setOpaque(true);
            String label = doc.title != null ? doc.title : "Untitled";
            JButton tabBtn = new JButton(label);
            tabBtn.setFont(new Font("SansSerif", idx == activeDocumentIndex ? Font.BOLD : Font.PLAIN, 11));
            tabBtn.setMargin(new Insets(2, 6, 2, 6));
            if (idx == activeDocumentIndex) {
                tabBtn.setBackground(new Color(70, 130, 180));
                tabBtn.setForeground(Color.WHITE);
            }
            tabBtn.addActionListener(e -> switchDocument(idx));
            tabComponent.add(tabBtn);
            if (documents.size() > 1) {
                JButton closeBtn = new JButton("\u00d7");
                closeBtn.setFont(new Font("SansSerif", Font.BOLD, 12));
                closeBtn.setMargin(new Insets(0, 3, 0, 3));
                closeBtn.setFocusable(false);
                closeBtn.addActionListener(e -> closeTab(idx));
                tabComponent.add(closeBtn);
            }
            tabBar.add(tabComponent);
        }
        JButton newTabBtn = new JButton("+");
        newTabBtn.setToolTipText("Open new tab");
        newTabBtn.setMargin(new Insets(2, 6, 2, 6));
        newTabBtn.setFocusable(false);
        newTabBtn.addActionListener(e -> openNewTab());
        tabBar.add(newTabBtn);
        tabBar.revalidate();
        tabBar.repaint();
    }

    private class PrefabRenderer extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
            JLabel lbl = (JLabel) super.getListCellRendererComponent(l, v, i, s, f);
            Prefab p = (Prefab) v;
            BufferedImage img = new BufferedImage(60, 60, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            int ts = 60 / Math.max(p.data.length, p.data[0].length);
            for (int r = 0; r < p.data.length; r++)
                for (int c = 0; c < p.data[0].length; c++)
                    if (p.data[r][c] > 0 && activeLayerIndex != -1 && p.data[r][c]-1 < layers.get(activeLayerIndex).tiles.size())
                        g.drawImage(layers.get(activeLayerIndex).tiles.get(p.data[r][c]-1).getImage(), c*ts, r*ts, ts, ts, null);
            g.dispose(); lbl.setIcon(new ImageIcon(img)); lbl.setText(p.name); return lbl;
        }
    }

    public static void main(String[] args) { SwingUtilities.invokeLater(TileMapEditor::new); }
}