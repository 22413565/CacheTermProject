import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

public final class CacheSimulator extends JFrame {
    private static final long serialVersionUID = 1L;
    private static final String EMPTY = "—";
    private static final Color BACKGROUND = new Color(0xF2F5FA);
    private static final Color INK = new Color(0x172A44);
    private static final Color ACCENT = new Color(0x244FA0);
    private static final Color MUTED = new Color(0x495E78);
    private static final Color DIVIDER = new Color(0xD7E0ED);
    private static final Color MISS = new Color(0xA13824);
    private static final Color HIT = new Color(0x17664D);
    private static final Font ADDRESS_FONT = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    private enum Scenario {
        FIRST_EVICTION("같은 세트에 5개 블록", "0x00000 0x10000 0x20000 0x30000 0x40000"),
        RECENCY("첫 블록 다시 접근", "0x00000 0x10000 0x20000 0x30000 0x00000 0x40000 0x00000"),
        HISTORY("8개 블록 반복 접근", "0x10000 0x20000 0x30000 0x40000 0x50000 0x10000 0x60000 0x10000 0x20000 0x60000\n"
                + "0x70000 0x30000 0x40000 0x10000 0x60000 0x80000 0x20000 0x30000 0x40000 0x10000"),
        TWO_SETS("두 세트와 블록 내 주소", "0x00000 0x00040 0x0003F 0x10000 0x10040 0x20000 0x30000 0x40000 0x00041"),
        CUSTOM("직접 입력", "");

        final String label;
        final String addresses;

        Scenario(String label, String addresses) {
            this.label = label;
            this.addresses = addresses;
        }

        @Override public String toString() { return label; }
    }

    private final CacheTrace backend;
    private final JComboBox<Scenario> scenario = new JComboBox<>(Scenario.values());
    private final JComboBox<CacheTrace.Policy> policy = new JComboBox<>(CacheTrace.Policy.values());
    private final JTextArea addresses = new JTextArea(Scenario.FIRST_EVICTION.addresses, 2, 54);
    private final JTextField seed = new JTextField("1", 11);
    private final JButton step = new JButton("한 단계 실행");
    private final JButton all = new JButton("전체 실행");
    private final JButton reset = new JButton("초기화");
    private final JLabel status = new JLabel("실행 대기");
    private final JLabel progress = new JLabel("0단계");
    private final JLabel comparisonSeed = new JLabel("Random 고정 시드 1");
    private final StepModel steps = new StepModel();
    private final ComparisonModel comparisons = new ComparisonModel();
    private final JTable stepTable = makeTable(steps);
    private final JTable comparisonTable = makeTable(comparisons);
    private CacheTrace.Run run;
    private boolean busy;
    private boolean changingScenario;

    private CacheSimulator(Path executable) {
        super("통합 L2 캐시 교체 시뮬레이터");
        backend = new CacheTrace(executable);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(930, 630));

        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBackground(BACKGROUND);
        content.setBorder(BorderFactory.createEmptyBorder(16, 20, 14, 20));
        content.add(createSettings(), BorderLayout.NORTH);
        content.add(createResults(), BorderLayout.CENTER);
        setContentPane(content);
        wireControls();
        updateControls();
        setSize(1120, 730);
        setLocationRelativeTo(null);
    }

    private JPanel createSettings() {
        JPanel header = new JPanel(new BorderLayout(0, 10));
        header.setOpaque(false);
        JPanel heading = new JPanel(new BorderLayout(16, 0));
        heading.setOpaque(false);
        JLabel title = new JLabel(getTitle());
        title.setForeground(INK);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 23f));
        heading.add(title, BorderLayout.WEST);
        JLabel configuration = new JLabel("1,024세트  /  64 B 블록  /  4-way  /  256 KiB");
        configuration.setForeground(MUTED);
        heading.add(configuration, BorderLayout.EAST);
        header.add(heading, BorderLayout.NORTH);

        JPanel settings = new JPanel(new GridBagLayout());
        settings.setBackground(Color.WHITE);
        settings.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(DIVIDER),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        addSetting(settings, new JLabel("시나리오"), 0, 0, 1, 0);
        addSetting(settings, scenario, 1, 0, 1, 0);
        addSetting(settings, new JLabel("교체 정책"), 2, 0, 1, 0);
        addSetting(settings, policy, 3, 0, 1, 0);
        addSetting(settings, new JLabel("Random 시드"), 4, 0, 1, 0);
        addSetting(settings, seed, 5, 0, 1, 0);
        addSetting(settings, Box.createHorizontalGlue(), 6, 0, 1, 1);

        JLabel inputLabel = new JLabel("접근 주소열");
        inputLabel.setLabelFor(addresses);
        addresses.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        addresses.setLineWrap(true);
        addresses.setWrapStyleWord(true);
        addresses.setToolTipText("10진수 또는 0x로 시작하는 16진수. 공백, 쉼표, 줄바꿈으로 구분.");
        seed.setToolTipText("0부터 4294967295까지의 고정 시드");
        addSetting(settings, inputLabel, 0, 1, 1, 0);
        addSetting(settings, new JScrollPane(addresses), 1, 1, 6, 1);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 0));
        actions.setOpaque(false);
        step.setBackground(ACCENT);
        step.setForeground(Color.WHITE);
        step.setOpaque(true);
        actions.add(step);
        actions.add(all);
        actions.add(reset);
        addSetting(settings, actions, 0, 2, 4, 0);
        status.setForeground(MUTED);
        status.setHorizontalAlignment(SwingConstants.RIGHT);
        addSetting(settings, status, 4, 2, 3, 1);
        header.add(settings, BorderLayout.CENTER);
        return header;
    }

    private static void addSetting(JPanel panel, Component component, int x, int y, int width, double weight) {
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = x;
        constraints.gridy = y;
        constraints.gridwidth = width;
        constraints.weightx = weight;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.insets = new Insets(4, 6, 4, 6);
        panel.add(component, constraints);
    }

    private JPanel createResults() {
        JPanel results = new JPanel(new BorderLayout(0, 10));
        results.setOpaque(false);
        int[] widths = {54, 140, 52, 72, 134, 134, 134, 134, 134, 75};
        for (int col = 0; col < widths.length; col++) {
            stepTable.getColumnModel().getColumn(col).setPreferredWidth(widths[col]);
        }
        stepTable.setDefaultRenderer(Object.class, new StepRenderer());
        stepTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        progress.setForeground(MUTED);
        results.add(section("단계별 결과", progress, stepTable, 170), BorderLayout.CENTER);

        comparisonSeed.setForeground(MUTED);
        comparisonTable.setFocusable(false);
        comparisonTable.setRowSelectionAllowed(false);
        results.add(section("정책 비교 · 전체 주소열", comparisonSeed, comparisonTable, 126), BorderLayout.SOUTH);
        return results;
    }

    private static JPanel section(String name, JLabel detail, JTable table, int height) {
        JPanel pane = new JPanel(new BorderLayout());
        pane.setBorder(BorderFactory.createLineBorder(DIVIDER));
        pane.setBackground(Color.WHITE);
        JPanel heading = new JPanel(new BorderLayout());
        heading.setOpaque(false);
        heading.setBorder(BorderFactory.createEmptyBorder(7, 11, 7, 11));
        JLabel label = new JLabel(name);
        label.setForeground(INK);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 15f));
        heading.add(label, BorderLayout.WEST);
        heading.add(detail, BorderLayout.EAST);
        pane.add(heading, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setColumnHeaderView(table.getTableHeader());
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setPreferredSize(new Dimension(500, height));
        pane.add(scroll, BorderLayout.CENTER);
        return pane;
    }

    private static JTable makeTable(AbstractTableModel model) {
        JTable table = new JTable(model);
        table.setRowHeight(25);
        table.setForeground(INK);
        table.setGridColor(DIVIDER);
        table.setFillsViewportHeight(true);
        table.setShowVerticalLines(false);
        table.setSelectionBackground(new Color(0xDCE9FF));
        table.setSelectionForeground(INK);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setPreferredSize(new Dimension(0, 25));
        table.getTableHeader().setFont(table.getTableHeader().getFont().deriveFont(Font.BOLD));
        table.setDefaultRenderer(Object.class, new CenteredRenderer());
        return table;
    }

    private void wireControls() {
        scenario.addActionListener(event -> {
            if (changingScenario) return;
            Scenario selected = (Scenario) scenario.getSelectedItem();
            if (selected != Scenario.CUSTOM) {
                changingScenario = true;
                addresses.setText(selected.addresses);
                changingScenario = false;
            }
            resetResults();
        });
        addresses.getDocument().addDocumentListener(onEdit(() -> {
            if (changingScenario) return;
            changingScenario = true;
            scenario.setSelectedItem(Scenario.CUSTOM);
            changingScenario = false;
            resetResults();
        }));
        seed.getDocument().addDocumentListener(onEdit(this::resetResults));
        policy.addActionListener(event -> resetResults());
        step.addActionListener(event -> execute(false));
        all.addActionListener(event -> execute(true));
        reset.addActionListener(event -> resetResults());
    }

    private static DocumentListener onEdit(Runnable action) {
        return new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { action.run(); }
            @Override public void removeUpdate(DocumentEvent event) { action.run(); }
            @Override public void changedUpdate(DocumentEvent event) { action.run(); }
        };
    }

    private void resetResults() {
        run = null;
        steps.setSteps(List.of());
        comparisons.setSummaries(List.of());
        progress.setText("0단계");
        comparisonSeed.setText("Random 고정 시드 " + (seed.getText().isBlank() ? EMPTY : seed.getText().strip()));
        setStatus("실행 대기", false);
        updateControls();
    }

    private void execute(boolean showAll) {
        if (busy) return;
        if (run != null) {
            reveal(showAll);
            return;
        }

        long fixedSeed;
        try {
            String input = seed.getText().strip();
            fixedSeed = Long.parseLong(input);
            if (!input.matches("[0-9]+") || fixedSeed > 0xFFFF_FFFFL) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            setStatus("시드는 0~4294967295 사이의 정수로 입력하세요.", true);
            seed.requestFocusInWindow();
            return;
        }

        CacheTrace.Policy selected = (CacheTrace.Policy) policy.getSelectedItem();
        String input = addresses.getText();
        busy = true;
        setStatus("C 시뮬레이터 실행 중…", false);
        updateControls();
        new SwingWorker<CacheTrace.Run, Void>() {
            @Override protected CacheTrace.Run doInBackground() throws Exception {
                return backend.simulate(selected, fixedSeed, input);
            }

            @Override protected void done() {
                busy = false;
                try {
                    run = get();
                    steps.setSteps(run.steps());
                    comparisons.setSummaries(run.summaries());
                    comparisonSeed.setText("Random 고정 시드 " + fixedSeed);
                    reveal(showAll);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    setStatus("실행이 중단됐습니다.", true);
                } catch (ExecutionException failed) {
                    setStatus(failed.getCause().getMessage(), true);
                }
                updateControls();
            }
        }.execute();
    }

    private void reveal(boolean showAll) {
        int total = run.steps().size();
        int visible = showAll ? total : Math.min(total, steps.getRowCount() + 1);
        steps.reveal(visible);
        int last = visible - 1;
        stepTable.setRowSelectionInterval(last, last);
        var nextRow = stepTable.getCellRect(last, 0, true);
        nextRow.x = stepTable.getVisibleRect().x;
        nextRow.width = 1;
        stepTable.scrollRectToVisible(nextRow);
        progress.setText(visible + " / " + total + "단계");
        setStatus(visible == total ? "전체 실행 완료" : "다음 접근 실행 가능", false);
        updateControls();
    }

    private void updateControls() {
        boolean remaining = run == null || steps.getRowCount() < run.steps().size();
        step.setEnabled(!busy && remaining);
        all.setEnabled(!busy && remaining);
        reset.setEnabled(!busy);
        scenario.setEnabled(!busy);
        policy.setEnabled(!busy);
        addresses.setEditable(!busy);
        seed.setEditable(!busy);
    }

    private void setStatus(String text, boolean error) {
        String message = text == null ? "실행 중 오류가 발생했습니다." : text;
        status.setText(message.lines().findFirst().orElse(""));
        status.setToolTipText(error ? message.replace('\n', ' ') : null);
        status.setForeground(error ? MISS : MUTED);
    }

    private static final class StepModel extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private static final String[] HEADERS = {"순서", "주소", "세트", "HIT/MISS", "Way 0", "Way 1", "Way 2",
                "Way 3", "퇴출 블록", "누적 미스"};
        private List<String[]> data = List.of();
        private int visible;

        void setSteps(List<String[]> data) {
            this.data = data;
            visible = 0;
            fireTableDataChanged();
        }

        void reveal(int count) {
            int firstNew = visible;
            visible = count;
            if (firstNew < count) fireTableRowsInserted(firstNew, count - 1);
        }

        @Override public int getRowCount() { return visible; }
        @Override public int getColumnCount() { return HEADERS.length; }
        @Override public String getColumnName(int column) { return HEADERS[column]; }
        @Override public Object getValueAt(int row, int column) {
            String value = data.get(row)[column];
            return value.isEmpty() ? EMPTY : value;
        }
    }

    private static final class ComparisonModel extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private static final String[] HEADERS = {"교체 정책", "히트 횟수", "미스 횟수", "미스율"};
        private List<CacheTrace.Summary> summaries = List.of();

        void setSummaries(List<CacheTrace.Summary> summaries) {
            this.summaries = summaries;
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return CacheTrace.Policy.values().length; }
        @Override public int getColumnCount() { return HEADERS.length; }
        @Override public String getColumnName(int column) { return HEADERS[column]; }
        @Override public Object getValueAt(int row, int column) {
            if (column == 0) return CacheTrace.Policy.values()[row].label;
            if (summaries.isEmpty()) return EMPTY;
            CacheTrace.Summary summary = summaries.get(row);
            return switch (column) {
                case 1 -> summary.hits();
                case 2 -> summary.misses();
                default -> String.format(Locale.ROOT, "%.2f%%", summary.missPercent());
            };
        }
    }

    private static class CenteredRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;
        CenteredRenderer() { setHorizontalAlignment(SwingConstants.CENTER); }
    }

    private static final class StepRenderer extends CenteredRenderer {
        private static final long serialVersionUID = 1L;
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                                  boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            boolean addressColumn = column == 1 || (column >= 4 && column <= 8);
            setFont(addressColumn ? ADDRESS_FONT
                    : table.getFont().deriveFont(column == 3 ? Font.BOLD : Font.PLAIN));
            setForeground(INK);
            if (column == 3) setForeground("HIT".equals(value) ? HIT : MISS);
            if (column == 8 && !EMPTY.equals(value)) setForeground(MISS);
            if (EMPTY.equals(value)) setForeground(MUTED);
            if (!selected) setBackground(row % 2 == 0 ? Color.WHITE : BACKGROUND);
            return this;
        }
    }

    public static void main(String[] args) {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "cache_trace.exe" : "cache_trace";
        Path path = args.length == 0 ? Path.of("build", executable) : Path.of(args[0]);
        SwingUtilities.invokeLater(() -> new CacheSimulator(path).setVisible(true));
    }
}
