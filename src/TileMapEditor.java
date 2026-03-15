import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Stack;
import java.io.*;
import javax.imageio.ImageIO;

public class TileMapEditor extends JFrame {
    // --- ADJUSTABLE SETTINGS ---
    private int SCROLL_SPEED = 25;
    private final double ZOOM_SENSITIVITY = 1.1;
    private final int BASE_TILE_SIZE = 40;
    private boolean showGrid = true;
    // ---------------------------

    private enum Tool { PENCIL, ERASER, BUCKET, SELECT }
    private enum LayerType { BACKGROUND, DECORATION, BUILDING }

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

    public TileMapEditor() {
        if (!showSetupDialog()) System.exit(0);

        assetRoot = chooseAssetFolder("Select Asset Folder (Containing background_tiles, etc.)");
        if (assetRoot == null) System.exit(0);

        layers.add(new Layer("Background", LayerType.BACKGROUND, rows, cols));
        layers.add(new Layer("Decoration", LayerType.DECORATION, rows, cols));
        layers.add(new Layer("Building", LayerType.BUILDING, rows, cols));

        initializeUI();
        setupKeyBindings();
        loadAllAssets();
        refreshPaletteUI();
        updateMatrixPreview();
    }

    private boolean showSetupDialog() {
        JTextField rowField = new JTextField("20", 5), colField = new JTextField("20", 5);
        JPanel panel = new JPanel();
        panel.add(new JLabel("Rows:")); panel.add(rowField);
        panel.add(new JLabel("Cols:")); panel.add(colField);
        if (JOptionPane.showConfirmDialog(null, panel, "Dimensions", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            try {
                rows = Integer.parseInt(rowField.getText());
                cols = Integer.parseInt(colField.getText());
            } catch (Exception e) { rows = 20; cols = 20; }
            return true;
        }
        return false;
    }

    private File chooseAssetFolder(String title) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(title);
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        return (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) ? chooser.getSelectedFile() : null;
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
        setTitle("Tile Map Editor - Layer Order Management");
        setSize(1400, 900);
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        tilePalette = new JPanel(new GridLayout(0, 2, 5, 5));
        JScrollPane paletteScroll = new JScrollPane(tilePalette);
        paletteScroll.setBorder(BorderFactory.createTitledBorder("Tiles"));

        JPanel toolPicker = new JPanel(new GridLayout(2, 2));
        JButton pencilBtn = new JButton("Pencil"), eraserBtn = new JButton("Eraser"),
                bucketBtn = new JButton("Bucket"), selectBtn = new JButton("Select");
        pencilBtn.addActionListener(e -> currentTool = Tool.PENCIL);
        eraserBtn.addActionListener(e -> currentTool = Tool.ERASER);
        bucketBtn.addActionListener(e -> currentTool = Tool.BUCKET);
        selectBtn.addActionListener(e -> { currentTool = Tool.SELECT; selectionRect = null; });
        toolPicker.add(pencilBtn); toolPicker.add(eraserBtn); toolPicker.add(bucketBtn); toolPicker.add(selectBtn);

        JPanel leftPanel = new JPanel(new BorderLayout());
        leftPanel.add(toolPicker, BorderLayout.NORTH);
        leftPanel.add(paletteScroll, BorderLayout.CENTER);

        JTabbedPane rightTabs = new JTabbedPane();
        JPanel layerPanel = new JPanel(new BorderLayout());
        layerListModel = new DefaultListModel<>();
        for (Layer l : layers) layerListModel.addElement(l);
        layerListUI = new JList<>(layerListModel);
        layerListUI.setSelectedIndex(0);
        layerListUI.addListSelectionListener(e -> {
            activeLayerIndex = layerListUI.getSelectedIndex();
            refreshPaletteUI();
            updateMatrixPreview();
        });

        // Layer Action Buttons
        JPanel layerActionButtons = new JPanel(new GridLayout(2, 3));
        JButton addLayer = new JButton("+"), delLayer = new JButton("-"), renLayer = new JButton("Rename");
        JButton moveUp = new JButton("Up"), moveDown = new JButton("Down"), toggleVis = new JButton("Hide/Show");

        addLayer.addActionListener(e -> addNewLayer());
        delLayer.addActionListener(e -> deleteLayer());
        renLayer.addActionListener(e -> renameLayer());
        moveUp.addActionListener(e -> moveLayer(-1));
        moveDown.addActionListener(e -> moveLayer(1));
        toggleVis.addActionListener(e -> {
            if (activeLayerIndex != -1) {
                layers.get(activeLayerIndex).visible = !layers.get(activeLayerIndex).visible;
                layerListUI.repaint();
                mapCanvas.repaint();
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

        mapCanvas = new MapCanvas();
        JPanel centeringPanel = new JPanel(new GridBagLayout());
        centeringPanel.setBackground(Color.DARK_GRAY);
        centeringPanel.add(mapCanvas);
        JScrollPane canvasScroll = new JScrollPane(centeringPanel);
        canvasScroll.getVerticalScrollBar().setUnitIncrement(SCROLL_SPEED);
        canvasScroll.getHorizontalScrollBar().setUnitIncrement(SCROLL_SPEED);

        canvasScroll.addMouseWheelListener(e -> {
            if (e.isControlDown()) {
                if (e.getWheelRotation() < 0) zoomFactor *= ZOOM_SENSITIVITY;
                else zoomFactor /= ZOOM_SENSITIVITY;
                zoomFactor = Math.max(0.1, Math.min(zoomFactor, 5.0));
                mapCanvas.updatePreferredSize();
                centeringPanel.revalidate();
                mapCanvas.repaint();
            }
        });

        JSplitPane leftSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPanel, canvasScroll);
        leftSplit.setDividerLocation(200);
        JSplitPane rightSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftSplit, rightTabs);
        rightSplit.setDividerLocation(1150);
        rightSplit.setResizeWeight(1.0);

        add(rightSplit, BorderLayout.CENTER);

        JPanel toolBar = new JPanel();
        JCheckBox gridCheck = new JCheckBox("Show Grid", true);
        gridCheck.addActionListener(e -> { showGrid = gridCheck.isSelected(); mapCanvas.repaint(); });
        JButton saveBtn = new JButton("Save Project (Folder)"), loadBtn = new JButton("Load Project (Folder)");
        saveBtn.addActionListener(e -> saveMapToFolder());
        loadBtn.addActionListener(e -> loadMapFromFolder());
        toolBar.add(gridCheck); toolBar.add(saveBtn); toolBar.add(loadBtn);
        add(toolBar, BorderLayout.SOUTH);

        setVisible(true);
    }

    private void moveLayer(int direction) {
        int selected = layerListUI.getSelectedIndex();
        int target = selected + direction;
        if (selected != -1 && target >= 0 && target < layers.size()) {
            // Swap in ArrayList
            Collections.swap(layers, selected, target);

            // Swap in UI List Model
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
        Object[] message = { "Layer Name:", nameField, "Layer Type:", typeBox };

        int option = JOptionPane.showConfirmDialog(this, message, "Add New Layer", JOptionPane.OK_CANCEL_OPTION);
        if (option == JOptionPane.OK_OPTION && !nameField.getText().isEmpty()) {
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
            if (name != null) {
                layers.get(activeLayerIndex).name = name;
                layerListUI.repaint();
            }
        }
    }

    private void refreshPaletteUI() {
        tilePalette.removeAll();
        selectedTileIndex = -1;
        if (activeLayerIndex < 0 || activeLayerIndex >= layers.size()) return;

        Layer activeLayer = layers.get(activeLayerIndex);
        ArrayList<ImageIcon> currentSet = activeLayer.tiles;

        for (int i = 0; i < currentSet.size(); i++) {
            int index = i;
            JButton tBtn = new JButton(currentSet.get(i));
            tBtn.setPreferredSize(new Dimension(45, 45));
            tBtn.addActionListener(e -> {
                selectedTileIndex = index;
                currentTool = Tool.PENCIL;
                selectionRect = null;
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
            for (int c = 0; c < cols; c++) {
                sb.append(String.format("%02d ", data[r][c]));
            }
            sb.append("\n");
        }
        matrixPreview.setText(sb.toString());
    }

    private class MapCanvas extends JPanel {
        private Point startPoint;
        public MapCanvas() {
            updatePreferredSize();
            MouseAdapter ma = new MouseAdapter() {
                public void mousePressed(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (activeLayerIndex == -1) return;

                    if (currentTool == Tool.SELECT) {
                        if (selectionRect != null && selectionRect.contains(c, r)) {
                            isDraggingSelection = true;
                            dragOffset.setLocation(c - selectionRect.x, r - selectionRect.y);
                            if (clipboard == null) { saveState(); grabSelection(); }
                        } else {
                            selectionRect = null; clipboard = null; isPasting = false;
                            startPoint = new Point(c, r);
                        }
                    } else if (isPasting) {
                        saveState(); placeClipboard(c, r); isPasting = false;
                    } else { handleDraw(e); }
                    repaint();
                }

                public void mouseDragged(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (currentTool == Tool.SELECT) {
                        if (isDraggingSelection) {
                            selectionRect.x = c - dragOffset.x; selectionRect.y = r - dragOffset.y;
                        } else if (startPoint != null) {
                            selectionRect = new Rectangle(Math.min(startPoint.x, c), Math.min(startPoint.y, r),
                                    Math.abs(startPoint.x - c) + 1, Math.abs(startPoint.y - r) + 1);
                        }
                    } else { handleDraw(e); }
                    repaint();
                }

                public void mouseReleased(MouseEvent e) {
                    if (isDraggingSelection) { finalizeMove(); isDraggingSelection = false; }
                    startPoint = null;
                    updateMatrixPreview();
                    repaint();
                }

                private void handleDraw(MouseEvent e) {
                    int ts = (int)(BASE_TILE_SIZE * zoomFactor);
                    int c = e.getX() / ts, r = e.getY() / ts;
                    if (r >= 0 && r < rows && c >= 0 && c < cols && activeLayerIndex != -1) {
                        int[][] data = layers.get(activeLayerIndex).data;
                        if (currentTool == Tool.BUCKET) { saveState(); floodFill(r, c, data[r][c], selectedTileIndex + 1); }
                        else if (currentTool == Tool.PENCIL && selectedTileIndex != -1) {
                            if(data[r][c] != selectedTileIndex+1){ saveState(); data[r][c] = selectedTileIndex+1; }
                        }
                        else if (currentTool == Tool.ERASER) {
                            if(data[r][c] != 0){ saveState(); data[r][c] = 0; }
                        }
                        updateMatrixPreview();
                    }
                }
            };
            addMouseListener(ma); addMouseMotionListener(ma);
        }

        public void updatePreferredSize() {
            setPreferredSize(new Dimension((int)(cols * BASE_TILE_SIZE * zoomFactor), (int)(rows * BASE_TILE_SIZE * zoomFactor)));
        }

        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            int ts = (int)(BASE_TILE_SIZE * zoomFactor);
            g.setColor(new Color(30, 30, 30));
            g.fillRect(0, 0, getWidth(), getHeight());

            // Rendering order is determined by the order in the ArrayList
            // First in list = Bottom layer
            for (Layer layer : layers) {
                if (!layer.visible) continue;
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++) {
                        int t = layer.data[r][c] - 1;
                        if (t >= 0 && t < layer.tiles.size())
                            g.drawImage(layer.tiles.get(t).getImage(), c * ts, r * ts, ts, ts, null);
                    }
                }
            }
            if (showGrid) {
                g.setColor(new Color(100, 100, 100, 50));
                for (int i = 0; i <= cols; i++) g.drawLine(i * ts, 0, i * ts, rows * ts);
                for (int i = 0; i <= rows; i++) g.drawLine(0, i * ts, cols * ts, i * ts);
            }
            if (selectionRect != null) {
                g.setColor(new Color(0, 255, 255, 40));
                g.fillRect(selectionRect.x * ts, selectionRect.y * ts, selectionRect.width * ts, selectionRect.height * ts);
                g.setColor(Color.CYAN);
                g.drawRect(selectionRect.x * ts, selectionRect.y * ts, selectionRect.width * ts, selectionRect.height * ts);
            }
        }
    }

    private void grabSelection() {
        int[][] data = layers.get(activeLayerIndex).data;
        clipboard = new int[selectionRect.height][selectionRect.width];
        for (int r = 0; r < selectionRect.height; r++)
            for (int c = 0; c < selectionRect.width; c++) {
                int mr = selectionRect.y + r, mc = selectionRect.x + c;
                if (mr >= 0 && mr < rows && mc >= 0 && mc < cols) { clipboard[r][c] = data[mr][mc]; data[mr][mc] = 0; }
            }
    }

    private void finalizeMove() {
        if (clipboard == null) return;
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < clipboard.length; r++)
            for (int c = 0; c < clipboard[0].length; c++) {
                int mr = selectionRect.y + r, mc = selectionRect.x + c;
                if (mr >= 0 && mr < rows && mc >= 0 && mc < cols) data[mr][mc] = clipboard[r][c];
            }
        clipboard = null;
    }

    private void placeClipboard(int startC, int startR) {
        if (clipboard == null) return;
        int[][] data = layers.get(activeLayerIndex).data;
        for (int r = 0; r < clipboard.length; r++)
            for (int c = 0; c < clipboard[0].length; c++) {
                int mr = startR + r, mc = startC + c;
                if (mr >= 0 && mr < rows && mc >= 0 && mc < cols) data[mr][mc] = clipboard[r][c];
            }
    }

    private void saveState() {
        int[][][] state = new int[layers.size()][rows][cols];
        for (int i = 0; i < layers.size(); i++) {
            for (int r = 0; r < rows; r++) state[i][r] = Arrays.copyOf(layers.get(i).data[r], cols);
        }
        undoStack.push(state); redoStack.clear();
    }

    private void undo() {
        if (!undoStack.isEmpty()) {
            int[][][] prevState = undoStack.pop();
            for (int i = 0; i < Math.min(layers.size(), prevState.length); i++) {
                layers.get(i).data = prevState[i];
            }
            mapCanvas.repaint();
            updateMatrixPreview();
        }
    }

    private void floodFill(int r, int c, int target, int replace) {
        int[][] data = layers.get(activeLayerIndex).data;
        if (target == replace || r < 0 || r >= rows || c < 0 || c >= cols || data[r][c] != target) return;
        data[r][c] = replace;
        floodFill(r+1, c, target, replace); floodFill(r-1, c, target, replace);
        floodFill(r, c+1, target, replace); floodFill(r, c-1, target, replace);
    }

    private void setupKeyBindings() {
        InputMap im = getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = getRootPane().getActionMap();
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), "undo");
        am.put("undo", new AbstractAction() { public void actionPerformed(ActionEvent e) { undo(); } });
    }

    private void saveMapToFolder() {
        File folder = chooseAssetFolder("Select Destination Folder for Export");
        if (folder != null) {
            try {
                PrintWriter master = new PrintWriter(new FileWriter(new File(folder, "project_config.txt")));
                master.println(layers.size() + "," + rows + "," + cols);
                for (Layer l : layers) {
                    master.println(l.name + ":" + l.type);
                    File layerFile = new File(folder, l.name + ".txt");
                    PrintWriter out = new PrintWriter(new FileWriter(layerFile));
                    for (int r = 0; r < rows; r++) {
                        for (int c = 0; c < cols; c++) {
                            out.print(l.data[r][c] + (c == cols - 1 ? "" : ","));
                        }
                        out.println();
                    }
                    out.close();
                }
                master.close();
                JOptionPane.showMessageDialog(this, "Exported " + layers.size() + " layer files to " + folder.getName());
            } catch (IOException ex) { ex.printStackTrace(); }
        }
    }

    private void loadMapFromFolder() {
        File folder = chooseAssetFolder("Select Folder to Load Project From");
        if (folder != null) {
            File configFile = new File(folder, "project_config.txt");
            if (!configFile.exists()) {
                JOptionPane.showMessageDialog(this, "No project_config.txt found!");
                return;
            }
            try (BufferedReader in = new BufferedReader(new FileReader(configFile))) {
                String[] header = in.readLine().split(",");
                int L = Integer.parseInt(header[0]), R = Integer.parseInt(header[1]), C = Integer.parseInt(header[2]);
                this.rows = R; this.cols = C;
                layers.clear();
                layerListModel.clear();
                for (int l = 0; l < L; l++) {
                    String line = in.readLine();
                    String name = line.split(":")[0];
                    LayerType type = LayerType.valueOf(line.split(":")[1]);
                    Layer nl = new Layer(name, type, R, C);
                    File layerDataFile = new File(folder, name + ".txt");
                    if (layerDataFile.exists()) {
                        BufferedReader layerReader = new BufferedReader(new FileReader(layerDataFile));
                        for (int r = 0; r < R; r++) {
                            String[] vals = layerReader.readLine().split(",");
                            for (int c = 0; c < C; c++) nl.data[r][c] = Integer.parseInt(vals[c]);
                        }
                        layerReader.close();
                    }
                    loadTilesForLayer(nl);
                    layers.add(nl);
                    layerListModel.addElement(nl);
                }
                activeLayerIndex = 0;
                layerListUI.setSelectedIndex(0);
                mapCanvas.updatePreferredSize();
                mapCanvas.repaint();
            } catch (Exception ex) { JOptionPane.showMessageDialog(this, "Load Error: " + ex.getMessage()); }
        }
    }

    public static void main(String[] args) { SwingUtilities.invokeLater(TileMapEditor::new); }
}