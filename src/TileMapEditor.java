import javax.swing.*;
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
    private JScrollPane canvasScroll;

    private JTextArea matrixArea;
    private JTextArea interactiveFileArea;

    private double zoomFactor = 1.0;
    private JList<Layer> layerListUI;
    private DefaultListModel<Layer> layerListModel;

    private Stack<int[][][]> undoStack = new Stack<>();
    private Stack<int[][][]> redoStack = new Stack<>();

    private static DefaultComboBoxModel<String> teleporterLinks = new DefaultComboBoxModel<>(new String[]{"MARKET", "WORLD", "<Add New...>"});

    private static class TileData {
        String name;
        String role;
        int x, y;
        ArrayList<String> dialogues = new ArrayList<>();
        String worldLink = "";
        String specificLink = "";
        ArrayList<String> items = new ArrayList<>();

        TileData(String name, String role, int x, int y, String dialoguesRaw) {
            this.name = name;
            this.role = role;
            this.x = x;
            this.y = y;
            if (dialoguesRaw != null && !dialoguesRaw.isEmpty()) {
                this.dialogues = new ArrayList<>(Arrays.asList(dialoguesRaw.split("\\n")));
            }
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
                try {
                    rows = Integer.parseInt(rowField.getText());
                    cols = Integer.parseInt(colField.getText());
                } catch (Exception e) { rows = 20; cols = 20; }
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
        setSize(1450, 900);
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        tilePalette = new JPanel(new GridLayout(0, 2, 5, 5));
        JScrollPane paletteScroll = new JScrollPane(tilePalette);
        paletteScroll.setBorder(BorderFactory.createTitledBorder("Tiles"));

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
        JButton savePrefBtn = new JButton("Save Select");
        JButton delPrefBtn = new JButton("Delete");
        savePrefBtn.addActionListener(e -> createPrefabFromSelection());
        delPrefBtn.addActionListener(e -> deleteSelectedPrefab());
        prefabControls.add(savePrefBtn); prefabControls.add(delPrefBtn);
        prefabPanel.add(prefabControls, BorderLayout.SOUTH);

        JSplitPane leftSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, paletteScroll, prefabPanel);
        leftSplit.setDividerLocation(400);

        JPanel toolPicker = new JPanel(new GridLayout(3, 2));
        JButton pencilBtn = new JButton("Pencil (B)"), eraserBtn = new JButton("Eraser (E)"),
                bucketBtn = new JButton("Bucket (G)"), selectBtn = new JButton("Select (S)"),
                eyedropBtn = new JButton("Eyedrop (I)"), spawnBtn = new JButton("Set Spawn");
        pencilBtn.addActionListener(e -> { currentTool = Tool.PENCIL; isPasting = false; });
        eraserBtn.addActionListener(e -> { currentTool = Tool.ERASER; isPasting = false; });
        bucketBtn.addActionListener(e -> { currentTool = Tool.BUCKET; isPasting = false; });
        selectBtn.addActionListener(e -> { currentTool = Tool.SELECT; selectionRect = null; isPasting = false; });
        eyedropBtn.addActionListener(e -> { currentTool = Tool.EYEDROP; isPasting = false; });
        spawnBtn.addActionListener(e -> { currentTool = Tool.SPAWN_SETTER; isPasting = false; });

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
            activeLayerIndex = layerListUI.getSelectedIndex();
            if (activeLayerIndex != -1) { refreshPaletteUI(); updateFileTabs(); filterPrefabsByLayer(); }
        });
        JPanel layerActionButtons = new JPanel(new GridLayout(2, 3));
        JButton addLayer = new JButton("+"), delLayer = new JButton("-"), renLayer = new JButton("Ren"),
                moveUp = new JButton("Up"), moveDown = new JButton("Dn"), toggleVis = new JButton("Vis");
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
        centeringPanel.setBackground(Color.DARK_GRAY);
        centeringPanel.add(mapCanvas);
        canvasScroll = new JScrollPane(centeringPanel);
        canvasScroll.getVerticalScrollBar().setUnitIncrement(SCROLL_SPEED);
        canvasScroll.getHorizontalScrollBar().setUnitIncrement(SCROLL_SPEED);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftContainer, canvasScroll);
        mainSplit.setDividerLocation(250);
        JSplitPane finalSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, mainSplit, mainTabs);
        finalSplit.setDividerLocation(1050);
        add(finalSplit, BorderLayout.CENTER);

        JPanel toolBar = new JPanel();
        JCheckBox gridCheck = new JCheckBox("Show Grid", true);
        gridCheck.addActionListener(e -> { showGrid = gridCheck.isSelected(); mapCanvas.repaint(); });
        JButton saveBtn = new JButton("Save Project"), loadBtn = new JButton("Load Project");
        saveBtn.addActionListener(e -> saveMapToFolder()); loadBtn.addActionListener(e -> loadMapFromFolder());
        toolBar.add(gridCheck); toolBar.add(saveBtn); toolBar.add(loadBtn);
        add(toolBar, BorderLayout.SOUTH);

        setLocationRelativeTo(null);
        setVisible(true);
    }

    private int getFolderId(int tileValue) {
        if (tileValue >= 1 && tileValue <= 5) return 1;
        if (tileValue >= 6 && tileValue <= 10) return 2;
        if (tileValue >= 11 && tileValue <= 15) return 3;
        if (tileValue >= 16 && tileValue <= 20) return 4;
        if (tileValue >= 21 && tileValue <= 25) return 5;
        if (tileValue >= 26 && tileValue <= 29) return tileValue;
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
        String[] roleOptions = {"TrainerNPC", "MarketNPC", "NPC", "GymLeader", "GymMaster", "Backpack", "Teleporter", "Exit"};
        JComboBox<String> rCombo = new JComboBox<>(roleOptions);
        if (existing != null) rCombo.setSelectedItem(existing.role);

        JPanel dialoguePanel = new JPanel(new BorderLayout());
        JTextArea dArea = new JTextArea(existing != null ? String.join("\n", existing.dialogues) : "", 5, 20);
        dialoguePanel.add(new JLabel("Dialogues:"), BorderLayout.NORTH);
        dialoguePanel.add(new JScrollPane(dArea), BorderLayout.CENTER);

        JPanel telePanel = new JPanel(new GridBagLayout());
        GridBagConstraints tgbc = new GridBagConstraints();
        tgbc.fill = GridBagConstraints.HORIZONTAL; tgbc.insets = new Insets(5, 5, 5, 5);

        JComboBox<String> worldLinkCombo = new JComboBox<>(teleporterLinks);
        JComboBox<String> linkCombo = new JComboBox<>(teleporterLinks);

        if (existing != null && "Teleporter".equals(existing.role)) {
            worldLinkCombo.setSelectedItem(existing.worldLink);
            linkCombo.setSelectedItem(existing.specificLink);
        }

        ActionListener linkSyncAction = e -> {
            JComboBox<?> source = (JComboBox<?>) e.getSource();
            Object selected = source.getSelectedItem();
            if ("<Add New...>".equals(selected)) {
                String newVal = JOptionPane.showInputDialog("Enter new World Link name:");
                if (newVal != null && !newVal.trim().isEmpty()) {
                    String formatted = newVal.toUpperCase();
                    teleporterLinks.insertElementAt(formatted, teleporterLinks.getSize() - 1);
                    worldLinkCombo.setSelectedItem(formatted);
                    linkCombo.setSelectedItem(formatted);
                } else { source.setSelectedIndex(0); }
            } else if (source == worldLinkCombo) {
                linkCombo.setSelectedItem(selected);
            }
        };

        worldLinkCombo.addActionListener(linkSyncAction);
        linkCombo.addActionListener(linkSyncAction);

        tgbc.gridx = 0; tgbc.gridy = 0; telePanel.add(new JLabel("WorldLink:"), tgbc);
        tgbc.gridx = 1; telePanel.add(worldLinkCombo, tgbc);
        tgbc.gridx = 0; tgbc.gridy = 1; telePanel.add(new JLabel("Link:"), tgbc);
        tgbc.gridx = 1; telePanel.add(linkCombo, tgbc);

        JPanel backpackPanel = new JPanel(new BorderLayout());
        DefaultListModel<String> itemModel = new DefaultListModel<>();
        if (existing != null && "Backpack".equals(existing.role)) for (String item : existing.items) itemModel.addElement(item);
        JList<String> itemList = new JList<>(itemModel);
        JButton addItemBtn = new JButton("Add Item"), removeItemBtn = new JButton("Remove");
        addItemBtn.addActionListener(e -> {
            String item = JOptionPane.showInputDialog("Enter item name:");
            if (item != null && !item.isEmpty()) itemModel.addElement(item);
        });
        removeItemBtn.addActionListener(e -> { if(itemList.getSelectedIndex() != -1) itemModel.remove(itemList.getSelectedIndex()); });
        JPanel itemBtns = new JPanel(); itemBtns.add(addItemBtn); itemBtns.add(removeItemBtn);
        backpackPanel.add(new JLabel("Items:"), BorderLayout.NORTH);
        backpackPanel.add(new JScrollPane(itemList), BorderLayout.CENTER);
        backpackPanel.add(itemBtns, BorderLayout.SOUTH);

        JPanel roleSpecificSwitcher = new JPanel(new CardLayout());
        roleSpecificSwitcher.add(new JPanel(), "NONE");
        roleSpecificSwitcher.add(telePanel, "TELEPORTER");
        roleSpecificSwitcher.add(backpackPanel, "BACKPACK");

        rCombo.addActionListener(e -> {
            CardLayout cl = (CardLayout) roleSpecificSwitcher.getLayout();
            String selectedRole = (String) rCombo.getSelectedItem();
            if ("Teleporter".equals(selectedRole)) cl.show(roleSpecificSwitcher, "TELEPORTER");
            else if ("Backpack".equals(selectedRole)) cl.show(roleSpecificSwitcher, "BACKPACK");
            else cl.show(roleSpecificSwitcher, "NONE");
            dialog.pack();
        });

        CardLayout cl = (CardLayout) roleSpecificSwitcher.getLayout();
        String initialRole = (String) rCombo.getSelectedItem();
        if ("Teleporter".equals(initialRole)) cl.show(roleSpecificSwitcher, "TELEPORTER");
        else if ("Backpack".equals(initialRole)) cl.show(roleSpecificSwitcher, "BACKPACK");
        else cl.show(roleSpecificSwitcher, "NONE");

        gbc.gridx = 0; gbc.gridy = 0; dialog.add(new JLabel("Name:"), gbc);
        gbc.gridx = 1; dialog.add(nField, gbc);
        gbc.gridx = 0; gbc.gridy = 1; dialog.add(new JLabel("Role:"), gbc);
        gbc.gridx = 1; dialog.add(rCombo, gbc);
        gbc.gridx = 0; gbc.gridy = 2; gbc.gridwidth = 2; dialog.add(dialoguePanel, gbc);
        gbc.gridy = 3; dialog.add(roleSpecificSwitcher, gbc);

        JButton saveBtn = new JButton("Save Data");
        gbc.gridy = 4; dialog.add(saveBtn, gbc);

        saveBtn.addActionListener(e -> {
            TileData td = new TileData(nField.getText(), (String)rCombo.getSelectedItem(), x, y, dArea.getText());
            if ("Teleporter".equals(td.role)) {
                td.worldLink = (String) worldLinkCombo.getSelectedItem();
                td.specificLink = (String) linkCombo.getSelectedItem();
            }
            if ("Backpack".equals(td.role)) for (int i = 0; i < itemModel.size(); i++) td.items.add(itemModel.get(i));
            currentLayer.interactiveMetadata.put(x + "," + y, td);
            updateFileTabs(); dialog.dispose();
        });

        dialog.pack(); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
    }

    private String browseTeleporterFromWorld(File folder) {
        File configFile = new File(folder, "project_config.txt");
        if (!configFile.exists()) {
            JOptionPane.showMessageDialog(this, "Not a valid project folder.");
            return null;
        }

        ArrayList<String> teleNames = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new FileReader(configFile))) {
            String header = br.readLine();
            String line;
            while ((line = br.readLine()) != null) {
                String layerName = line.split(":")[0];
                File layerFile = new File(folder, layerName + ".txt");
                if (layerFile.exists()) {
                    BufferedReader lr = new BufferedReader(new FileReader(layerFile));
                    String lLine;
                    boolean inMetadata = false;
                    while ((lLine = lr.readLine()) != null) {
                        if (lLine.equals("[METADATA]")) { inMetadata = true; continue; }
                        if (inMetadata) {
                            String[] p = lLine.split("\\|");
                            if (p.length >= 2 && "Teleporter".equals(p[1])) teleNames.add(p[0]);
                        }
                    }
                    lr.close();
                }
            }
        } catch (Exception e) { e.printStackTrace(); }

        if (teleNames.isEmpty()) {
            JOptionPane.showMessageDialog(this, "No teleporters found in selected world.");
            return null;
        }

        String selection = (String) JOptionPane.showInputDialog(this, "Select a Teleporter to link to:",
                "Remote Teleporters", JOptionPane.QUESTION_MESSAGE, null, teleNames.toArray(), teleNames.get(0));
        return selection;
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
                int currentTileValue = l.data[td.y][td.x];
                int folderId = getFolderId(currentTileValue);
                interactiveSb.append(td.name).append("|").append(td.role).append("|").append(folderId).append("|").append(td.x).append("|").append(td.y).append("|");

                if ("Teleporter".equals(td.role)) {
                    interactiveSb.append(td.worldLink).append("~").append(td.specificLink);
                } else if ("Backpack".equals(td.role)) {
                    interactiveSb.append(String.join(";", td.items));
                } else if ("Exit".equals(td.role)) {
                    interactiveSb.append("");
                }

                interactiveSb.append("|").append(String.join(";", td.dialogues)).append("\n");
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
            MouseAdapter ma = new MouseAdapter() {
                public void mousePressed(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (r < 0 || r >= rows || c < 0 || c >= cols) return;
                    if (currentTool == Tool.SPAWN_SETTER) {
                        spawnPoint.setLocation(c, r);
                        updateFileTabs(); repaint(); return;
                    }
                    Layer currentLayer = layers.get(activeLayerIndex);
                    if (currentLayer.type == LayerType.INTERACTIVE && currentLayer.data[r][c] > 0) showInteractivePopup(c, r);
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
                public void mouseDragged(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    mousePos.setLocation(e.getX(), e.getY());
                    if (currentTool == Tool.SELECT && startPoint != null && !isDraggingSelection) {
                        selectionRect = new Rectangle(Math.min(startPoint.x, c), Math.min(startPoint.y, r), Math.abs(startPoint.x - c) + 1, Math.abs(startPoint.y - r) + 1);
                    } else if (isDraggingSelection) {
                        selectionRect.x = c - dragOffset.x; selectionRect.y = r - dragOffset.y;
                    } else if (currentTool != Tool.SELECT && currentTool != Tool.PREFAB_STAMP && currentTool != Tool.SPAWN_SETTER) handleDraw(e);
                    repaint();
                }
                public void mouseReleased(MouseEvent e) { if (isDraggingSelection) { finalizeMove(); isDraggingSelection = false; } startPoint = null; updateFileTabs(); repaint(); }
                public void mouseMoved(MouseEvent e) { mousePos.setLocation(e.getX(), e.getY()); repaint(); }
                public void mouseWheelMoved(MouseWheelEvent e) {
                    if (e.isControlDown()) {
                        zoomFactor = Math.max(0.1, zoomFactor * (e.getWheelRotation() < 0 ? ZOOM_SENSITIVITY : 1/ZOOM_SENSITIVITY));
                        updatePreferredSize(); revalidate(); repaint();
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
        }
        private void handleDraw(MouseEvent e) {
            int ts = (int)(BASE_TILE_SIZE * zoomFactor);
            int c = e.getX() / ts, r = e.getY() / ts;
            if (r >= 0 && r < rows && c >= 0 && c < cols) {
                int[][] data = layers.get(activeLayerIndex).data;
                if (currentTool == Tool.PENCIL && selectedTileIndex != -1) { if(data[r][c] != selectedTileIndex+1) { saveState(); data[r][c] = selectedTileIndex + 1; updateFileTabs(); } }
                else if (currentTool == Tool.ERASER) { if(data[r][c] != 0) { saveState(); data[r][c] = 0; layers.get(activeLayerIndex).interactiveMetadata.remove(c + "," + r); updateFileTabs(); } }
                else if (currentTool == Tool.BUCKET) { saveState(); floodFill(r, c, data[r][c], selectedTileIndex + 1); updateFileTabs(); }
            }
        }
        private void handleEyedrop(int c, int r) { int val = layers.get(activeLayerIndex).data[r][c]; if (val > 0) { selectedTileIndex = val - 1; currentTool = Tool.PENCIL; } }
        public void updatePreferredSize() { setPreferredSize(new Dimension((int)(cols * BASE_TILE_SIZE * zoomFactor), (int)(rows * BASE_TILE_SIZE * zoomFactor))); }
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
                        if (t >= 0 && t < l.tiles.size()) g.drawImage(l.tiles.get(t).getImage(), c * ts, r * ts, ts, ts, null);
                    }
            }
            g.setColor(Color.RED); g.drawOval(spawnPoint.x * ts, spawnPoint.y * ts, ts, ts); g.fillOval(spawnPoint.x * ts + ts/4, spawnPoint.y * ts + ts/4, ts/2, ts/2);
            int mouseC = mousePos.x / ts, mouseR = mousePos.y / ts;
            if (mouseC >= 0 && mouseC < cols && mouseR >= 0 && mouseR < rows) {
                Graphics2D g2 = (Graphics2D) g.create(); g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.5f));
                if (isPasting && clipboard != null) {
                    for (int r = 0; r < clipboard.length; r++)
                        for (int c = 0; c < clipboard[0].length; c++) {
                            int t = clipboard[r][c] - 1;
                            if (t >= 0 && (mouseC + c) < cols && (mouseR + r) < rows)
                                g2.drawImage(layers.get(activeLayerIndex).tiles.get(t).getImage(), (mouseC + c) * ts, (mouseR + r) * ts, ts, ts, null);
                        }
                } else if (currentTool == Tool.PENCIL && selectedTileIndex != -1) {
                    Layer l = layers.get(activeLayerIndex);
                    if (selectedTileIndex < l.tiles.size()) g2.drawImage(l.tiles.get(selectedTileIndex).getImage(), mouseC * ts, mouseR * ts, ts, ts, null);
                } else if (currentTool == Tool.PREFAB_STAMP && selectedPrefab != null) {
                    for (int r = 0; r < selectedPrefab.data.length; r++)
                        for (int c = 0; c < selectedPrefab.data[0].length; c++) {
                            int t = selectedPrefab.data[r][c] - 1;
                            if (t >= 0 && (mouseC + c) < cols && (mouseR + r) < rows)
                                g2.drawImage(layers.get(activeLayerIndex).tiles.get(t).getImage(), (mouseC + c) * ts, (mouseR + r) * ts, ts, ts, null);
                        }
                } else if (currentTool == Tool.SPAWN_SETTER) { g2.setColor(Color.RED); g2.drawOval(mouseC * ts, mouseR * ts, ts, ts); }
                g2.dispose();
            }
            if (showGrid) {
                g.setColor(new Color(255, 255, 255, 25));
                for (int i = 0; i <= cols; i++) g.drawLine(i * ts, 0, i * ts, rows * ts);
                for (int i = 0; i <= rows; i++) g.drawLine(0, i * ts, cols * ts, i * ts);
            }
            if (selectionRect != null) {
                g.setColor(new Color(0, 200, 255, 40)); g.fillRect(selectionRect.x * ts, selectionRect.y * ts, selectionRect.width * ts, selectionRect.height * ts);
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
        saveState(); int[][] data = layers.get(activeLayerIndex).data;
        clipboard = new int[selectionRect.height][selectionRect.width];
        for (int r = 0; r < selectionRect.height; r++)
            for (int c = 0; c < selectionRect.width; c++) {
                clipboard[r][c] = data[selectionRect.y + r][selectionRect.x + c];
                data[selectionRect.y + r][selectionRect.x + c] = 0;
            }
    }
    private void finalizeMove() {
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < clipboard.length; r++)
            for (int c = 0; c < clipboard[0].length; c++)
                if (selectionRect.y+r < rows && selectionRect.x+c < cols) data[selectionRect.y+r][selectionRect.x+c] = clipboard[r][c];
        clipboard = null;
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
        floodFill(r+1, c, t, rep); floodFill(r-1, c, t, rep); floodFill(r, c+1, t, rep); floodFill(r, c-1, t, rep);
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
    private void redo() { if (!redoStack.isEmpty()) { saveState(); int[][][] n = redoStack.pop(); for (int i = 0; i < layers.size(); i++) layers.get(i).data = n[i]; mapCanvas.repaint(); updateFileTabs(); } }

    private void loadAllAssets() { for (Layer l : layers) loadTilesForLayer(l); }
    private void loadTilesForLayer(Layer l) {
        String fn = switch (l.type) { case BACKGROUND->"background_tiles"; case DECORATION->"decoration_tiles"; case BUILDING->"building_tiles"; case INTERACTIVE->"interactive_tiles"; };
        File f = new File(assetRoot, fn);
        if (f.exists() && f.isDirectory()) {
            File[] imgs = f.listFiles((dir, name) -> name.toLowerCase().matches("\\d+\\.(png|jpg|gif)"));
            if (imgs != null) {
                Arrays.sort(imgs, (f1,f2)->Integer.compare(Integer.parseInt(f1.getName().split("\\.")[0]), Integer.parseInt(f2.getName().split("\\.")[0])));
                for (File img : imgs) { try { l.tiles.add(new ImageIcon(ImageIO.read(img).getScaledInstance(40,40,Image.SCALE_SMOOTH))); } catch(Exception e){} }
            }
        }
    }
    private void refreshPaletteUI() {
        tilePalette.removeAll(); if (activeLayerIndex == -1) return;
        Layer l = layers.get(activeLayerIndex);
        for (int i=0; i<l.tiles.size(); i++) {
            int idx = i; JButton b = new JButton(l.tiles.get(i)); b.addActionListener(e->{ selectedTileIndex=idx; currentTool=Tool.PENCIL; }); tilePalette.add(b);
        }
        tilePalette.revalidate(); tilePalette.repaint();
    }
    private void loadExistingPrefabs() {
        File pd = new File(assetRoot, "prefabs");
        if (pd.exists() && pd.isDirectory()) {
            File[] fs = pd.listFiles((dir, name) -> name.toLowerCase().endsWith(".txt"));
            if (fs != null) for (File f : fs) {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String[] head = br.readLine().split(",");
                    LayerType t = LayerType.valueOf(head[0]); int r = Integer.parseInt(head[1]), c = Integer.parseInt(head[2]);
                    int[][] d = new int[r][c];
                    for (int i=0; i<r; i++) { String[] v = br.readLine().split(","); for (int j=0; j<c; j++) d[i][j]=Integer.parseInt(v[j]); }
                    prefabs.add(new Prefab(f.getName().replace(".txt",""), d, t));
                } catch(Exception e){}
            }
        }
        filterPrefabsByLayer();
    }
    private void createPrefabFromSelection() {
        if (selectionRect == null) return;
        String name = JOptionPane.showInputDialog("Prefab Name:");
        if (name != null) {
            int[][] d = new int[selectionRect.height][selectionRect.width];
            for (int r=0; r<selectionRect.height; r++) for (int c=0; c<selectionRect.width; c++) d[r][c] = layers.get(activeLayerIndex).data[selectionRect.y+r][selectionRect.x+c];
            Prefab p = new Prefab(name, d, layers.get(activeLayerIndex).type);
            prefabs.add(p); savePrefabToFile(p); filterPrefabsByLayer();
        }
    }
    private void savePrefabToFile(Prefab p) {
        File pd = new File(assetRoot, "prefabs"); if (!pd.exists()) pd.mkdirs();
        try (PrintWriter out = new PrintWriter(new FileWriter(new File(pd, p.name+".txt")))) {
            out.println(p.type+","+p.data.length+","+p.data[0].length);
            for (int[] row : p.data) { for (int i=0; i<row.length; i++) out.print(row[i]+(i==row.length-1?"":",")); out.println(); }
        } catch(Exception e){}
    }
    private void deleteSelectedPrefab() { Prefab s = prefabUI.getSelectedValue(); if (s!=null) { prefabs.remove(s); new File(assetRoot, "prefabs/"+s.name+".txt").delete(); filterPrefabsByLayer(); } }
    private void filterPrefabsByLayer() {
        if (activeLayerIndex == -1) return;
        LayerType t = layers.get(activeLayerIndex).type; filteredPrefabModel.clear();
        for (Prefab p : prefabs) if (p.type == t) filteredPrefabModel.addElement(p);
    }
    private void setupKeyBindings() {
        InputMap im = getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW); ActionMap am = getRootPane().getActionMap();
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), "undo"); am.put("undo", new AbstractAction(){public void actionPerformed(ActionEvent e){undo();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK), "redo"); am.put("redo", new AbstractAction(){public void actionPerformed(ActionEvent e){redo();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK), "copy"); am.put("copy", new AbstractAction(){public void actionPerformed(ActionEvent e){copySelection();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_V, InputEvent.CTRL_DOWN_MASK), "paste"); am.put("paste", new AbstractAction(){public void actionPerformed(ActionEvent e){startPasting();}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_B, 0), "pencil"); am.put("pencil", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.PENCIL;}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_E, 0), "eraser"); am.put("eraser", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.ERASER;}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_G, 0), "bucket"); am.put("bucket", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.BUCKET;}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_S, 0), "select"); am.put("select", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.SELECT; selectionRect=null;}});
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_I, 0), "eyedrop"); am.put("eyedrop", new AbstractAction(){public void actionPerformed(ActionEvent e){currentTool=Tool.EYEDROP;}});
    }
    private void copySelection() { if (selectionRect!=null) { clipboard = new int[selectionRect.height][selectionRect.width]; for (int r=0; r<selectionRect.height; r++) for (int c=0; c<selectionRect.width; c++) clipboard[r][c] = layers.get(activeLayerIndex).data[selectionRect.y+r][selectionRect.x+c]; } }
    private void startPasting() { if (clipboard!=null) { isPasting=true; currentTool=Tool.SELECT; selectionRect=null; } }
    private void addNewLayer() {
        JTextField n = new JTextField(); JComboBox<LayerType> t = new JComboBox<>(LayerType.values());
        if (JOptionPane.showConfirmDialog(null, new Object[]{"Name:",n,"Type:",t}, "Add", 2)==0) { Layer nl = new Layer(n.getText(),(LayerType)t.getSelectedItem(),rows,cols); loadTilesForLayer(nl); layers.add(nl); layerListModel.addElement(nl); }
    }
    private void deleteLayer() { if (layers.size()>1) { layers.remove(activeLayerIndex); layerListModel.remove(activeLayerIndex); activeLayerIndex=0; layerListUI.setSelectedIndex(0); mapCanvas.repaint(); } }
    private void renameLayer() { String n = JOptionPane.showInputDialog("New Name:"); if (n!=null) { layers.get(activeLayerIndex).name=n; layerListUI.repaint(); } }
    private void moveLayer(int d) { int i = activeLayerIndex; if (i+d>=0 && i+d<layers.size()) { Collections.swap(layers,i,i+d); Layer l = layerListModel.get(i); layerListModel.set(i,layerListModel.get(i+d)); layerListModel.set(i+d,l); layerListUI.setSelectedIndex(i+d); } }

    private void saveMapToFolder() {
        JFileChooser fc = new JFileChooser(); fc.setFileSelectionMode(1);
        if (fc.showSaveDialog(null)==0) {
            File f = fc.getSelectedFile();
            try {
                PrintWriter m = new PrintWriter(new FileWriter(new File(f, "project_config.txt")));
                m.println(layers.size()+","+rows+","+cols+","+spawnPoint.x+","+spawnPoint.y);
                for (Layer l : layers) {
                    m.println(l.name+":"+l.type);
                    PrintWriter o = new PrintWriter(new FileWriter(new File(f, l.name+".txt")));
                    for (int r=0; r<rows; r++) { for (int c=0; c<cols; c++) o.print(l.data[r][c]+(c==cols-1?"":",")); o.println(); }
                    o.println("[METADATA]");
                    for (TileData td : l.interactiveMetadata.values()) {
                        int currentTileId = l.data[td.y][td.x];
                        int folderId = getFolderId(currentTileId);

                        String mainExtra = "";
                        if ("Teleporter".equals(td.role)) {
                            mainExtra = td.worldLink + "~" + td.specificLink;
                        } else if ("Backpack".equals(td.role)) {
                            mainExtra = String.join(";", td.items);
                        } else if ("Exit".equals(td.role)) {
                            mainExtra = "";
                        }

                        String dialogues = String.join(";", td.dialogues);
                        o.println(td.name+"|"+td.role+"|"+folderId+"|"+td.x+"|"+td.y+"|"+mainExtra+"|"+dialogues);
                    }
                    o.close();
                }
                m.close();
            } catch(Exception e){}
        }
    }
    private boolean loadMapFromFolder() {
        JFileChooser fc = new JFileChooser(); fc.setFileSelectionMode(1);
        if (fc.showOpenDialog(null)==0) {
            File f = fc.getSelectedFile();
            try (BufferedReader br = new BufferedReader(new FileReader(new File(f, "project_config.txt")))) {
                String[] h = br.readLine().split(",");
                int L = Integer.parseInt(h[0]); rows = Integer.parseInt(h[1]); cols = Integer.parseInt(h[2]);
                if (h.length >= 5) spawnPoint.setLocation(Integer.parseInt(h[3]), Integer.parseInt(h[4]));
                layers.clear();
                for (int i=0; i<L; i++) {
                    String[] info = br.readLine().split(":"); Layer nl = new Layer(info[0], LayerType.valueOf(info[1]), rows, cols);
                    File df = new File(f, nl.name+".txt");
                    if (df.exists()) {
                        BufferedReader dr = new BufferedReader(new FileReader(df));
                        for (int r=0; r<rows; r++) { String[] v = dr.readLine().split(","); for (int c=0; c<cols; c++) nl.data[r][c]=Integer.parseInt(v[c]); }
                        String line; while((line=dr.readLine())!=null) {
                            if (line.equals("[METADATA]")) continue; String[] p = line.split("\\|");
                            if (p.length >= 6) {
                                TileData td = new TileData(p[0],p[1],Integer.parseInt(p[3]),Integer.parseInt(p[4]),"");
                                if ("Teleporter".equals(td.role)) {
                                    String[] links = p[5].split("~");
                                    td.worldLink = links[0];
                                    if (links.length > 1) td.specificLink = links[1];
                                } else if ("Backpack".equals(td.role)) {
                                    if (!p[5].isEmpty()) td.items.addAll(Arrays.asList(p[5].split(";")));
                                } else if ("Exit".equals(td.role)) {
                                    // Exit logic handled
                                }
                                if (p.length >= 7) td.dialogues.addAll(Arrays.asList(p[6].split(";")));
                                nl.interactiveMetadata.put(p[3]+","+p[4], td);
                            }
                        }
                        dr.close();
                    }
                    layers.add(nl);
                }
                return true;
            } catch(Exception e){}
        }
        return false;
    }
    private JPanel createShortcutTab() { JPanel p = new JPanel(new BorderLayout()); p.add(new JScrollPane(new JTable(new Object[][]{{"Pencil","B"},{"Eraser","E"},{"Bucket","G"},{"Select","S"},{"Eyedrop","I"},{"Undo","Ctrl+Z"},{"Redo","Ctrl+Y"},{"H-Scroll","Shift+Wheel"}}, new String[]{"Action","Key"}))); return p; }
    private class PrefabRenderer extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
            JLabel lbl = (JLabel)super.getListCellRendererComponent(l,v,i,s,f); Prefab p = (Prefab)v;
            BufferedImage img = new BufferedImage(60,60,2); Graphics2D g = img.createGraphics();
            int ts = 60/Math.max(p.data.length,p.data[0].length);
            for (int r=0; r<p.data.length; r++) for (int c=0; c<p.data[0].length; c++) if (p.data[r][c]>0 && activeLayerIndex!=-1 && p.data[r][c]-1<layers.get(activeLayerIndex).tiles.size()) g.drawImage(layers.get(activeLayerIndex).tiles.get(p.data[r][c]-1).getImage(), c*ts, r*ts, ts, ts, null);
            g.dispose(); lbl.setIcon(new ImageIcon(img)); lbl.setText(p.name); return lbl;
        }
    }
    public static void main(String[] args) { SwingUtilities.invokeLater(TileMapEditor::new); }
}