import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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

    private enum Tool { PENCIL, ERASER, BUCKET, SELECT, PREFAB_STAMP, EYEDROP }
    // Added INTERACTIVE layer type
    private enum LayerType { BACKGROUND, DECORATION, BUILDING, INTERACTIVE }

    private Tool currentTool = Tool.PENCIL;
    private int rows, cols;
    private File assetRoot;

    private ArrayList<Layer> layers = new ArrayList<>();
    private int activeLayerIndex = 0;

    private int selectedTileIndex = -1;
    private Rectangle selectionRect = null;
    private int[][] clipboard = null;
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
    private JTextArea matrixPreview;
    private double zoomFactor = 1.0;
    private JList<Layer> layerListUI;
    private DefaultListModel<Layer> layerListModel;

    private Stack<int[][][]> undoStack = new Stack<>();
    private Stack<int[][][]> redoStack = new Stack<>();

    private static class Layer {
        String name;
        LayerType type;
        int[][] data;
        boolean visible;
        ArrayList<ImageIcon> tiles;

        Layer(String name, LayerType type, int r, int c) {
            this.name = name;
            this.type = type;
            this.data = new int[r][c];
            this.visible = true;
            this.tiles = new ArrayList<>();
        }

        @Override
        public String toString() { return name + " [" + type + "]" + (visible ? "" : " (Hidden)"); }
    }

    private static class Prefab {
        String name;
        int[][] data;
        LayerType type;

        Prefab(String name, int[][] data, LayerType type) {
            this.name = name;
            this.data = data;
            this.type = type;
        }

        @Override
        public String toString() { return name; }
    }

    public TileMapEditor() {
        assetRoot = new File("src/assets");

        if (!assetRoot.exists() || !assetRoot.isDirectory()) {
            JOptionPane.showMessageDialog(null, "Asset folder not found at: " + assetRoot.getAbsolutePath() + "\nPlease ensure src/assets/ exists with tile folders.");
            System.exit(0);
        }

        if (!showSetupDialog()) System.exit(0);

        initializeUI();
        setupKeyBindings();
        loadAllAssets();
        loadExistingPrefabs();
        refreshPaletteUI();
        updateMatrixPreview();
    }

    private boolean showSetupDialog() {
        String[] options = {"Create New Map", "Load Existing Map"};
        int choice = JOptionPane.showOptionDialog(null, "How would you like to start?",
                "Startup Options", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                null, options, options[0]);

        if (choice == 1) return loadMapFromFolder();

        if (choice == 0) {
            JTextField rowField = new JTextField("20", 5), colField = new JTextField("20", 5);
            JPanel panel = new JPanel();
            panel.add(new JLabel("Rows:")); panel.add(rowField);
            panel.add(new JLabel("Cols:")); panel.add(colField);
            if (JOptionPane.showConfirmDialog(null, panel, "Dimensions", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                try {
                    rows = Integer.parseInt(rowField.getText());
                    cols = Integer.parseInt(colField.getText());
                } catch (Exception e) { rows = 20; cols = 20; }

                layers.add(new Layer("Background", LayerType.BACKGROUND, rows, cols));
                layers.add(new Layer("Decoration", LayerType.DECORATION, rows, cols));
                layers.add(new Layer("Building", LayerType.BUILDING, rows, cols));
                // Defaulting a new Interactive Layer for new projects
                layers.add(new Layer("Interactive", LayerType.INTERACTIVE, rows, cols));
                return true;
            }
        }
        return false;
    }

    private void loadAllAssets() {
        for (Layer layer : layers) {
            loadTilesForLayer(layer);
        }
    }

    private void loadTilesForLayer(Layer layer) {
        String folderName = "";
        switch (layer.type) {
            case BACKGROUND: folderName = "background_tiles"; break;
            case DECORATION: folderName = "decoration_tiles"; break;
            case BUILDING: folderName = "building_tiles"; break;
            case INTERACTIVE: folderName = "interactive_tiles"; break; // Added mapping
        }

        File folder = new File(assetRoot, folderName);
        layer.tiles.clear();
        if (folder.exists() && folder.isDirectory()) {
            File[] images = folder.listFiles((dir, name) -> name.toLowerCase().matches("\\d+\\.(png|jpg|gif)"));
            if (images != null) {
                Arrays.sort(images, (f1, f2) -> {
                    try {
                        return Integer.compare(Integer.parseInt(f1.getName().split("\\.")[0]),
                                Integer.parseInt(f2.getName().split("\\.")[0]));
                    } catch (Exception e) { return f1.getName().compareTo(f2.getName()); }
                });
                for (File imgFile : images) {
                    try {
                        layer.tiles.add(new ImageIcon(ImageIO.read(imgFile).getScaledInstance(40, 40, Image.SCALE_SMOOTH)));
                    } catch (IOException e) { e.printStackTrace(); }
                }
            }
        }
    }

    private void initializeUI() {
        setTitle("Tile Map Editor - Prefab & Copy/Paste");
        setSize(1400, 900);
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        // --- LEFT PANEL ---
        tilePalette = new JPanel(new GridLayout(0, 2, 5, 5));
        JScrollPane paletteScroll = new JScrollPane(tilePalette);
        paletteScroll.setBorder(BorderFactory.createTitledBorder("Tiles"));

        prefabUI = new JList<>(filteredPrefabModel);
        prefabUI.setCellRenderer(new PrefabRenderer());
        prefabUI.addListSelectionListener(e -> {
            selectedPrefab = prefabUI.getSelectedValue();
            if (selectedPrefab != null) {
                currentTool = Tool.PREFAB_STAMP;
                isPasting = false;
                selectionRect = null;
                selectedTileIndex = -1;
            }
        });

        currentPrefabTypeLabel = new JLabel("Prefabs (Select a layer)");
        currentPrefabTypeLabel.setFont(new Font("SansSerif", Font.BOLD, 12));

        JPanel prefabControls = new JPanel(new GridLayout(1, 2));
        JButton savePrefBtn = new JButton("Save Select");
        JButton delPrefBtn = new JButton("Delete");
        savePrefBtn.addActionListener(e -> createPrefabFromSelection());
        delPrefBtn.addActionListener(e -> deleteSelectedPrefab());
        prefabControls.add(savePrefBtn); prefabControls.add(delPrefBtn);

        JPanel prefabPanel = new JPanel(new BorderLayout());
        prefabPanel.add(currentPrefabTypeLabel, BorderLayout.NORTH);
        prefabPanel.add(new JScrollPane(prefabUI), BorderLayout.CENTER);
        prefabPanel.add(prefabControls, BorderLayout.SOUTH);
        prefabPanel.setBorder(BorderFactory.createTitledBorder("Prefabs"));

        JSplitPane leftSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, paletteScroll, prefabPanel);
        leftSplit.setDividerLocation(400);

        JPanel toolPicker = new JPanel(new GridLayout(3, 2));
        JButton pencilBtn = new JButton("Pencil (B)"), eraserBtn = new JButton("Eraser (E)"),
                bucketBtn = new JButton("Bucket (G)"), selectBtn = new JButton("Select (S)"),
                eyedropBtn = new JButton("Eyedrop (I)");
        pencilBtn.addActionListener(e -> { currentTool = Tool.PENCIL; isPasting = false; selectedPrefab = null; });
        eraserBtn.addActionListener(e -> { currentTool = Tool.ERASER; isPasting = false; selectedPrefab = null; });
        bucketBtn.addActionListener(e -> { currentTool = Tool.BUCKET; isPasting = false; selectedPrefab = null; });
        selectBtn.addActionListener(e -> { currentTool = Tool.SELECT; selectionRect = null; isPasting = false; selectedPrefab = null; });
        eyedropBtn.addActionListener(e -> { currentTool = Tool.EYEDROP; isPasting = false; selectedPrefab = null; });
        toolPicker.add(pencilBtn); toolPicker.add(eraserBtn); toolPicker.add(bucketBtn); toolPicker.add(selectBtn); toolPicker.add(eyedropBtn);

        JPanel leftContainer = new JPanel(new BorderLayout());
        leftContainer.add(toolPicker, BorderLayout.NORTH);
        leftContainer.add(leftSplit, BorderLayout.CENTER);

        // --- RIGHT TABS ---
        JTabbedPane rightTabs = new JTabbedPane();
        JPanel layerPanel = new JPanel(new BorderLayout());
        layerListModel = new DefaultListModel<>();
        for (Layer l : layers) layerListModel.addElement(l);
        layerListUI = new JList<>(layerListModel);
        layerListUI.setSelectedIndex(0);
        layerListUI.addListSelectionListener(e -> {
            activeLayerIndex = layerListUI.getSelectedIndex();
            if (activeLayerIndex != -1) {
                refreshPaletteUI();
                updateMatrixPreview();
                filterPrefabsByLayer();
            }
        });

        JPanel layerActionButtons = new JPanel(new GridLayout(2, 3));
        JButton addLayer = new JButton("+"), delLayer = new JButton("-"), renLayer = new JButton("Ren");
        JButton moveUp = new JButton("Up"), moveDown = new JButton("Dn"), toggleVis = new JButton("Vis");
        addLayer.addActionListener(e -> addNewLayer());
        delLayer.addActionListener(e -> deleteLayer());
        renLayer.addActionListener(e -> renameLayer());
        moveUp.addActionListener(e -> moveLayer(-1));
        moveDown.addActionListener(e -> moveLayer(1));
        toggleVis.addActionListener(e -> {
            if (activeLayerIndex != -1) {
                layers.get(activeLayerIndex).visible = !layers.get(activeLayerIndex).visible;
                layerListUI.repaint(); mapCanvas.repaint();
            }
        });
        layerActionButtons.add(addLayer); layerActionButtons.add(delLayer); layerActionButtons.add(renLayer);
        layerActionButtons.add(moveUp); layerActionButtons.add(moveDown); layerActionButtons.add(toggleVis);
        layerPanel.add(new JScrollPane(layerListUI), BorderLayout.CENTER);
        layerPanel.add(layerActionButtons, BorderLayout.SOUTH);

        matrixPreview = new JTextArea();
        matrixPreview.setEditable(false);
        matrixPreview.setFont(new Font("Monospaced", Font.PLAIN, 10));

        rightTabs.addTab("Layers", layerPanel);
        rightTabs.addTab("Matrix", new JScrollPane(matrixPreview));
        rightTabs.addTab("Shortcuts", createShortcutTab());

        // --- CENTER CANVAS ---
        mapCanvas = new MapCanvas();
        JPanel centeringPanel = new JPanel(new GridBagLayout());
        centeringPanel.setBackground(Color.DARK_GRAY);
        centeringPanel.add(mapCanvas);
        JScrollPane canvasScroll = new JScrollPane(centeringPanel);
        canvasScroll.getVerticalScrollBar().setUnitIncrement(SCROLL_SPEED);
        canvasScroll.getHorizontalScrollBar().setUnitIncrement(SCROLL_SPEED);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftContainer, canvasScroll);
        mainSplit.setDividerLocation(250);
        JSplitPane finalSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, mainSplit, rightTabs);
        finalSplit.setDividerLocation(1150);
        finalSplit.setResizeWeight(1.0);

        add(finalSplit, BorderLayout.CENTER);

        JPanel toolBar = new JPanel();
        JCheckBox gridCheck = new JCheckBox("Show Grid", true);
        gridCheck.addActionListener(e -> { showGrid = gridCheck.isSelected(); mapCanvas.repaint(); });
        JButton saveBtn = new JButton("Save Project"), loadBtn = new JButton("Load Project");
        saveBtn.addActionListener(e -> saveMapToFolder());
        loadBtn.addActionListener(e -> loadMapFromFolder());
        toolBar.add(gridCheck); toolBar.add(saveBtn); toolBar.add(loadBtn);
        add(toolBar, BorderLayout.SOUTH);

        setVisible(true);
    }

    private class PrefabRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
            Prefab p = (Prefab) value;
            int pRows = p.data.length, pCols = p.data[0].length;
            int thumbSize = 60;
            BufferedImage img = new BufferedImage(thumbSize, thumbSize, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            int tileSize = Math.max(2, thumbSize / Math.max(pRows, pCols));
            Layer activeLayer = (activeLayerIndex != -1) ? layers.get(activeLayerIndex) : null;
            if (activeLayer != null) {
                for (int r = 0; r < pRows; r++) {
                    for (int c = 0; c < pCols; c++) {
                        int tIdx = p.data[r][c] - 1;
                        if (tIdx >= 0 && tIdx < activeLayer.tiles.size()) {
                            g.drawImage(activeLayer.tiles.get(tIdx).getImage(), c * tileSize, r * tileSize, tileSize, tileSize, null);
                        }
                    }
                }
            }
            g.dispose();
            label.setIcon(new ImageIcon(img));
            label.setText("<html>" + p.name + "<br><font size='2'>" + pCols + "x" + pRows + "</font></html>");
            return label;
        }
    }

    private void filterPrefabsByLayer() {
        if (activeLayerIndex == -1) return;
        LayerType currentType = layers.get(activeLayerIndex).type;
        currentPrefabTypeLabel.setText("Viewing: " + currentType);
        filteredPrefabModel.clear();
        for (Prefab p : prefabs) if (p.type == currentType) filteredPrefabModel.addElement(p);
    }

    private void deleteSelectedPrefab() {
        Prefab selected = prefabUI.getSelectedValue();
        if (selected != null) {
            if (JOptionPane.showConfirmDialog(this, "Delete prefab '" + selected.name + "'?", "Delete", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                prefabs.remove(selected);
                new File(assetRoot, "prefabs/" + selected.name + ".txt").delete();
                filterPrefabsByLayer();
                selectedPrefab = null;
            }
        }
    }

    private void createPrefabFromSelection() {
        if (selectionRect == null || activeLayerIndex == -1) { JOptionPane.showMessageDialog(this, "Select an area first (S)."); return; }
        String name = JOptionPane.showInputDialog(this, "Enter Prefab Name:");
        if (name != null && !name.isEmpty()) {
            Layer layer = layers.get(activeLayerIndex);
            int[][] pData = new int[selectionRect.height][selectionRect.width];
            for (int r = 0; r < selectionRect.height; r++)
                for (int c = 0; c < selectionRect.width; c++)
                    pData[r][c] = layer.data[selectionRect.y + r][selectionRect.x + c];
            Prefab newPrefab = new Prefab(name, pData, layer.type);
            prefabs.add(newPrefab);
            savePrefabToFile(newPrefab);
            filterPrefabsByLayer();
        }
    }

    private void savePrefabToFile(Prefab prefab) {
        File prefabDir = new File(assetRoot, "prefabs");
        if (!prefabDir.exists()) prefabDir.mkdirs();
        try (PrintWriter out = new PrintWriter(new FileWriter(new File(prefabDir, prefab.name + ".txt")))) {
            out.println(prefab.type + "," + prefab.data.length + "," + prefab.data[0].length);
            for (int[] row : prefab.data) {
                for (int i = 0; i < row.length; i++) out.print(row[i] + (i == row.length - 1 ? "" : ","));
                out.println();
            }
        } catch (IOException e) { e.printStackTrace(); }
    }

    private void loadExistingPrefabs() {
        File prefabDir = new File(assetRoot, "prefabs");
        if (prefabDir.exists() && prefabDir.isDirectory()) {
            File[] files = prefabDir.listFiles((dir, name) -> name.toLowerCase().endsWith(".txt"));
            if (files != null) for (File f : files) {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String firstLine = br.readLine();
                    if(firstLine == null) continue;
                    String[] parts = firstLine.split(",");
                    LayerType type = LayerType.valueOf(parts[0]);
                    int r = Integer.parseInt(parts[1]), c = Integer.parseInt(parts[2]);
                    int[][] data = new int[r][c];
                    for (int i = 0; i < r; i++) {
                        String[] vals = br.readLine().split(",");
                        for (int j = 0; j < c; j++) data[i][j] = Integer.parseInt(vals[j]);
                    }
                    prefabs.add(new Prefab(f.getName().replace(".txt", ""), data, type));
                } catch (Exception e) { System.err.println("Could not load prefab: " + f.getName()); }
            }
        }
        filterPrefabsByLayer();
    }

    private JPanel createShortcutTab() {
        JPanel panel = new JPanel(new BorderLayout());
        String[] colNames = {"Action", "Shortcut"};
        Object[][] data = {
                {"Pencil", "B"}, {"Eraser", "E"}, {"Bucket", "G"}, {"Select", "S"}, {"Eyedrop", "I"},
                {"Zoom", "Ctrl + Wheel"}, {"Undo/Redo", "Ctrl+Z / Ctrl+Y"},
                {"Copy/Paste", "Ctrl+C / Ctrl+V"}, {"Delete Select", "Delete"},
                {"Duplicate (Select Mode)", "Right-Click Drag"}
        };
        JTable table = new JTable(data, colNames);
        table.setEnabled(false);
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        return panel;
    }

    private void setupKeyBindings() {
        JRootPane root = getRootPane();
        InputMap im = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = root.getActionMap();

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), "undo");
        am.put("undo", new AbstractAction() { public void actionPerformed(ActionEvent e) { undo(); } });
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK), "redo");
        am.put("redo", new AbstractAction() { public void actionPerformed(ActionEvent e) { redo(); } });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK), "copy");
        am.put("copy", new AbstractAction() { public void actionPerformed(ActionEvent e) { copySelection(); } });
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_V, InputEvent.CTRL_DOWN_MASK), "paste");
        am.put("paste", new AbstractAction() { public void actionPerformed(ActionEvent e) { startPasting(); } });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_S, 0), "selectT");
        am.put("selectT", new AbstractAction() { public void actionPerformed(ActionEvent e) { currentTool = Tool.SELECT; isPasting = false; mapCanvas.repaint(); } });
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_B, 0), "pencilT");
        am.put("pencilT", new AbstractAction() { public void actionPerformed(ActionEvent e) { currentTool = Tool.PENCIL; isPasting = false; mapCanvas.repaint(); } });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_E, 0), "eraserT");
        am.put("eraserT", new AbstractAction() { public void actionPerformed(ActionEvent e) { currentTool = Tool.ERASER; isPasting = false; mapCanvas.repaint(); } });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_I, 0), "eyedropT");
        am.put("eyedropT", new AbstractAction() { public void actionPerformed(ActionEvent e) { currentTool = Tool.EYEDROP; isPasting = false; mapCanvas.repaint(); } });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_G, 0), "bucketT");
        am.put("bucketT", new AbstractAction() { public void actionPerformed(ActionEvent e) { currentTool = Tool.BUCKET; isPasting = false; mapCanvas.repaint(); } });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "delTiles");
        am.put("delTiles", new AbstractAction() { public void actionPerformed(ActionEvent e) { deleteSelection(); } });
    }

    private void deleteSelection() {
        if (selectionRect != null && activeLayerIndex != -1) {
            saveState();
            int[][] data = layers.get(activeLayerIndex).data;
            for (int r = 0; r < selectionRect.height; r++)
                for (int c = 0; c < selectionRect.width; c++) {
                    int tr = selectionRect.y + r, tc = selectionRect.x + c;
                    if (tr >= 0 && tr < rows && tc >= 0 && tc < cols) data[tr][tc] = 0;
                }
            updateMatrixPreview(); mapCanvas.repaint();
        }
    }

    private void copySelection() {
        if (selectionRect == null || activeLayerIndex == -1) return;
        int[][] data = layers.get(activeLayerIndex).data;
        clipboard = new int[selectionRect.height][selectionRect.width];
        for (int r = 0; r < selectionRect.height; r++) {
            for (int c = 0; c < selectionRect.width; c++) {
                int tr = selectionRect.y + r, tc = selectionRect.x + c;
                clipboard[r][c] = (tr >= 0 && tr < rows && tc >= 0 && tc < cols) ? data[tr][tc] : 0;
            }
        }
        System.out.println("Copied selection to clipboard.");
    }

    private void startPasting() {
        if (clipboard != null) {
            isPasting = true;
            selectionRect = null;
            mapCanvas.repaint();
        }
    }

    private void moveLayer(int direction) {
        int selected = layerListUI.getSelectedIndex();
        int target = selected + direction;
        if (selected != -1 && target >= 0 && target < layers.size()) {
            Collections.swap(layers, selected, target);
            Layer temp = layerListModel.get(selected);
            layerListModel.set(selected, layerListModel.get(target));
            layerListModel.set(target, temp);
            layerListUI.setSelectedIndex(target);
            mapCanvas.repaint();
        }
    }

    private void addNewLayer() {
        JTextField nameField = new JTextField();
        JComboBox<LayerType> typeBox = new JComboBox<>(LayerType.values());
        Object[] msg = { "Name:", nameField, "Type:", typeBox };
        if (JOptionPane.showConfirmDialog(this, msg, "Add Layer", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            Layer nl = new Layer(nameField.getText(), (LayerType)typeBox.getSelectedItem(), rows, cols);
            loadTilesForLayer(nl);
            layers.add(nl);
            layerListModel.addElement(nl);
        }
    }

    private void deleteLayer() {
        if (layers.size() > 1 && activeLayerIndex != -1) {
            layers.remove(activeLayerIndex);
            layerListModel.remove(activeLayerIndex);
            activeLayerIndex = Math.max(0, activeLayerIndex - 1);
            layerListUI.setSelectedIndex(activeLayerIndex);
            mapCanvas.repaint();
        }
    }

    private void renameLayer() {
        if (activeLayerIndex != -1) {
            String name = JOptionPane.showInputDialog(this, "New Name:", layers.get(activeLayerIndex).name);
            if (name != null) { layers.get(activeLayerIndex).name = name; layerListUI.repaint(); }
        }
    }

    private void refreshPaletteUI() {
        tilePalette.removeAll();
        selectedTileIndex = -1;
        if (activeLayerIndex < 0 || activeLayerIndex >= layers.size()) return;
        Layer activeLayer = layers.get(activeLayerIndex);
        for (int i = 0; i < activeLayer.tiles.size(); i++) {
            int index = i;
            JButton tBtn = new JButton(activeLayer.tiles.get(i));
            tBtn.setPreferredSize(new Dimension(45, 45));
            tBtn.addActionListener(e -> {
                selectedTileIndex = index;
                currentTool = Tool.PENCIL;
                isPasting = false;
                selectedPrefab = null;
            });
            tilePalette.add(tBtn);
        }
        tilePalette.revalidate(); tilePalette.repaint();
    }

    private void updateMatrixPreview() {
        if (activeLayerIndex < 0 || activeLayerIndex >= layers.size()) return;
        StringBuilder sb = new StringBuilder();
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) sb.append(String.format("%02d ", data[r][c]));
            sb.append("\n");
        }
        matrixPreview.setText(sb.toString());
    }

    private class MapCanvas extends JPanel {
        private Point startPoint;
        private Point mousePos = new Point();

        public MapCanvas() {
            updatePreferredSize();
            MouseAdapter ma = new MouseAdapter() {
                public void mouseWheelMoved(MouseWheelEvent e) {
                    if (e.isControlDown()) {
                        zoomFactor = Math.max(0.1, Math.min(zoomFactor * (e.getWheelRotation() < 0 ? ZOOM_SENSITIVITY : 1/ZOOM_SENSITIVITY), 10.0));
                        updatePreferredSize(); revalidate(); repaint();
                    }
                }
                public void mousePressed(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (activeLayerIndex == -1) return;

                    if (SwingUtilities.isRightMouseButton(e)) {
                        if (currentTool == Tool.SELECT && selectionRect != null && selectionRect.contains(c, r)) {
                            saveState();
                            copySelection();
                            isPasting = true;
                        }
                        return;
                    }

                    if (isPasting) {
                        saveState();
                        placeClipboard(c, r);
                        isPasting = false;
                    } else if (currentTool == Tool.EYEDROP) {
                        handleEyedrop(c, r);
                    } else if (currentTool == Tool.PREFAB_STAMP && selectedPrefab != null) {
                        saveState();
                        stampPrefab(c, r);
                    } else if (currentTool == Tool.SELECT) {
                        if (selectionRect != null && selectionRect.contains(c, r)) {
                            isDraggingSelection = true;
                            dragOffset.setLocation(c - selectionRect.x, r - selectionRect.y);
                            grabSelection();
                        } else {
                            selectionRect = null;
                            startPoint = new Point(c, r);
                        }
                    } else handleDraw(e);
                    repaint();
                }
                public void mouseDragged(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    mousePos.setLocation(e.getX(), e.getY());

                    if (currentTool == Tool.SELECT && !isPasting && !SwingUtilities.isRightMouseButton(e)) {
                        if (isDraggingSelection) {
                            selectionRect.x = c - dragOffset.x;
                            selectionRect.y = r - dragOffset.y;
                        } else if (startPoint != null) {
                            selectionRect = new Rectangle(Math.min(startPoint.x, c), Math.min(startPoint.y, r),
                                    Math.abs(startPoint.x - c) + 1, Math.abs(startPoint.y - r) + 1);
                        }
                    } else if (currentTool != Tool.SELECT && currentTool != Tool.PREFAB_STAMP && !isPasting) {
                        handleDraw(e);
                    }
                    repaint();
                }
                public void mouseMoved(MouseEvent e) {
                    mousePos.setLocation(e.getX(), e.getY());
                    repaint();
                }
                public void mouseReleased(MouseEvent e) {
                    if (isDraggingSelection) { finalizeMove(); isDraggingSelection = false; }
                    startPoint = null; updateMatrixPreview(); repaint();
                }
                private void handleDraw(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (r >= 0 && r < rows && c >= 0 && c < cols) {
                        int[][] data = layers.get(activeLayerIndex).data;
                        if (currentTool == Tool.BUCKET) { saveState(); floodFill(r, c, data[r][c], selectedTileIndex + 1); }
                        else if (currentTool == Tool.PENCIL && selectedTileIndex != -1) {
                            if(data[r][c] != selectedTileIndex+1){ saveState(); data[r][c] = selectedTileIndex+1; }
                        }
                        else if (currentTool == Tool.ERASER) {
                            if(data[r][c] != 0){ saveState(); data[r][c] = 0; }
                        }
                    }
                }
                private void handleEyedrop(int c, int r) {
                    if (r >= 0 && r < rows && c >= 0 && c < cols) {
                        int val = layers.get(activeLayerIndex).data[r][c];
                        if (val > 0) { selectedTileIndex = val - 1; currentTool = Tool.PENCIL; }
                    }
                }
            };
            addMouseListener(ma); addMouseMotionListener(ma); addMouseWheelListener(ma);
        }

        public void updatePreferredSize() { setPreferredSize(new Dimension((int)(cols * BASE_TILE_SIZE * zoomFactor), (int)(rows * BASE_TILE_SIZE * zoomFactor))); }

        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            int ts = (int)(BASE_TILE_SIZE * zoomFactor);
            g.setColor(new Color(30, 30, 30)); g.fillRect(0, 0, getWidth(), getHeight());

            for (Layer layer : layers) {
                if (!layer.visible) continue;
                for (int r = 0; r < rows; r++)
                    for (int c = 0; c < cols; c++) {
                        int t = layer.data[r][c] - 1;
                        if (t >= 0 && t < layer.tiles.size()) g.drawImage(layer.tiles.get(t).getImage(), c * ts, r * ts, ts, ts, null);
                    }
            }

            if (showGrid) {
                g.setColor(new Color(100, 100, 100, 50));
                for (int i = 0; i <= cols; i++) g.drawLine(i * ts, 0, i * ts, rows * ts);
                for (int i = 0; i <= rows; i++) g.drawLine(0, i * ts, cols * ts, i * ts);
            }

            // Ghost Previews
            Layer activeLayer = (activeLayerIndex != -1) ? layers.get(activeLayerIndex) : null;
            if (activeLayer != null) {
                int mouseC = mousePos.x / ts, mouseR = mousePos.y / ts;
                Graphics2D g2 = (Graphics2D) g;
                g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.5f));

                if (isPasting && clipboard != null) {
                    for (int r = 0; r < clipboard.length; r++)
                        for (int c = 0; c < clipboard[0].length; c++) {
                            int t = clipboard[r][c] - 1;
                            if (t >= 0 && t < activeLayer.tiles.size())
                                g.drawImage(activeLayer.tiles.get(t).getImage(), (mouseC + c) * ts, (mouseR + r) * ts, ts, ts, null);
                        }
                } else if (currentTool == Tool.PREFAB_STAMP && selectedPrefab != null) {
                    for (int r = 0; r < selectedPrefab.data.length; r++)
                        for (int c = 0; c < selectedPrefab.data[0].length; c++) {
                            int t = selectedPrefab.data[r][c] - 1;
                            if (t >= 0 && t < activeLayer.tiles.size())
                                g.drawImage(activeLayer.tiles.get(t).getImage(), (mouseC + c) * ts, (mouseR + r) * ts, ts, ts, null);
                        }
                }
                else if ((currentTool == Tool.PENCIL || currentTool == Tool.BUCKET) && selectedTileIndex != -1) {
                    if (selectedTileIndex >= 0 && selectedTileIndex < activeLayer.tiles.size()) {
                        g.drawImage(activeLayer.tiles.get(selectedTileIndex).getImage(), mouseC * ts, mouseR * ts, ts, ts, null);
                    }
                }

                g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
            }

            if (selectionRect != null) {
                g.setColor(new Color(0, 255, 255, 40)); g.fillRect(selectionRect.x * ts, selectionRect.y * ts, selectionRect.width * ts, selectionRect.height * ts);
                g.setColor(Color.CYAN); g.drawRect(selectionRect.x * ts, selectionRect.y * ts, selectionRect.width * ts, selectionRect.height * ts);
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
        saveState();
        int[][] data = layers.get(activeLayerIndex).data;
        clipboard = new int[selectionRect.height][selectionRect.width];
        for (int r = 0; r < selectionRect.height; r++) {
            for (int c = 0; c < selectionRect.width; c++) {
                int tr = selectionRect.y + r, tc = selectionRect.x + c;
                if (tr >= 0 && tr < rows && tc >= 0 && tc < cols) {
                    clipboard[r][c] = data[tr][tc];
                    data[tr][tc] = 0;
                }
            }
        }
    }

    private void finalizeMove() {
        if (clipboard == null) return;
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < clipboard.length; r++) {
            for (int c = 0; c < clipboard[0].length; c++) {
                int tr = selectionRect.y + r, tc = selectionRect.x + c;
                if (tr >= 0 && tr < rows && tc >= 0 && tc < cols) data[tr][tc] = clipboard[r][c];
            }
        }
        clipboard = null;
    }

    private void placeClipboard(int sc, int sr) {
        if (clipboard == null) return;
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < clipboard.length; r++) {
            for (int c = 0; c < clipboard[0].length; c++) {
                int tr = sr + r, tc = sc + c;
                if (tr >= 0 && tr < rows && tc >= 0 && tc < cols) data[tr][tc] = clipboard[r][c];
            }
        }
    }

    private void saveState() {
        int[][][] s = new int[layers.size()][rows][cols];
        for (int i = 0; i < layers.size(); i++)
            for (int r = 0; r < rows; r++) s[i][r] = Arrays.copyOf(layers.get(i).data[r], cols);
        undoStack.push(s); redoStack.clear();
    }

    private void undo() {
        if (!undoStack.isEmpty()) {
            int[][][] current = new int[layers.size()][rows][cols];
            for (int i = 0; i < layers.size(); i++)
                for (int r = 0; r < rows; r++) current[i][r] = Arrays.copyOf(layers.get(i).data[r], cols);
            redoStack.push(current);
            int[][][] ps = undoStack.pop();
            for (int i = 0; i < Math.min(layers.size(), ps.length); i++) layers.get(i).data = ps[i];
            mapCanvas.repaint(); updateMatrixPreview();
        }
    }

    private void redo() {
        if (!redoStack.isEmpty()) {
            int[][][] current = new int[layers.size()][rows][cols];
            for (int i = 0; i < layers.size(); i++)
                for (int r = 0; r < rows; r++) current[i][r] = Arrays.copyOf(layers.get(i).data[r], cols);
            undoStack.push(current);
            int[][][] ns = redoStack.pop();
            for (int i = 0; i < Math.min(layers.size(), ns.length); i++) layers.get(i).data = ns[i];
            mapCanvas.repaint(); updateMatrixPreview();
        }
    }

    private void floodFill(int r, int c, int t, int rep) {
        int[][] data = layers.get(activeLayerIndex).data;
        if (t == rep || r < 0 || r >= rows || c < 0 || c >= cols || data[r][c] != t) return;
        data[r][c] = rep;
        floodFill(r+1, c, t, rep); floodFill(r-1, c, t, rep); floodFill(r, c+1, t, rep); floodFill(r, c-1, t, rep);
    }

    private File chooseAssetFolder(String title) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(title);
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        return (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) ? chooser.getSelectedFile() : null;
    }

    private void saveMapToFolder() {
        File folder = chooseAssetFolder("Export Destination");
        if (folder != null) {
            try {
                PrintWriter master = new PrintWriter(new FileWriter(new File(folder, "project_config.txt")));
                master.println(layers.size() + "," + rows + "," + cols);
                for (Layer l : layers) {
                    master.println(l.name + ":" + l.type);
                    PrintWriter out = new PrintWriter(new FileWriter(new File(folder, l.name + ".txt")));
                    for (int[] row : l.data) {
                        for (int i = 0; i < row.length; i++) out.print(row[i] + (i == row.length-1 ? "" : ","));
                        out.println();
                    }
                    out.close();
                }
                master.close();
                JOptionPane.showMessageDialog(this, "Project Saved!");
            } catch (IOException ex) { ex.printStackTrace(); }
        }
    }

    private boolean loadMapFromFolder() {
        File folder = chooseAssetFolder("Load Project Folder");
        if (folder == null) return false;
        File configFile = new File(folder, "project_config.txt");
        if (!configFile.exists()) return false;
        try (BufferedReader in = new BufferedReader(new FileReader(configFile))) {
            String line1 = in.readLine();
            if(line1 == null) return false;
            String[] header = line1.split(",");
            int L = Integer.parseInt(header[0]), R = Integer.parseInt(header[1]), C = Integer.parseInt(header[2]);
            this.rows = R; this.cols = C;
            this.layers.clear();
            for (int l = 0; l < L; l++) {
                String line = in.readLine();
                Layer nl = new Layer(line.split(":")[0], LayerType.valueOf(line.split(":")[1]), R, C);
                File dataFile = new File(folder, nl.name + ".txt");
                if (dataFile.exists()) {
                    BufferedReader dr = new BufferedReader(new FileReader(dataFile));
                    for (int r = 0; r < R; r++) {
                        String dataLine = dr.readLine();
                        if(dataLine == null) break;
                        String[] vals = dataLine.split(",");
                        for (int c = 0; c < C; c++) nl.data[r][c] = Integer.parseInt(vals[c]);
                    }
                    dr.close();
                }
                layers.add(nl);
            }
            loadAllAssets();
            if (layerListModel != null) {
                layerListModel.clear();
                for (Layer layer : layers) layerListModel.addElement(layer);
                layerListUI.setSelectedIndex(0);
            }
            return true;
        } catch (Exception ex) { ex.printStackTrace(); return false; }
    }

    public static void main(String[] args) { SwingUtilities.invokeLater(TileMapEditor::new); }
}