import javax.swing.*;
import java.awt.*;
import java.util.Random;
import java.util.Locale;

public class exercise1_extended {

    // 擲骰子的統計資料
    private int count = 0;
    private int total = 0;
    private final int[] frequency = new int[7]; // 使用索引 1～6
    private final Random random = new Random();

    // 建立 GUI 元件
    private final JFrame frame = new JFrame("骰子模擬器 - 進階版");
    private final JLabel infoLabel = new JLabel(
            "已擲 0 次，總和 0，平均 0.00", SwingConstants.CENTER);
    private final JLabel resultLabel = new JLabel(
            "按下擲骰子開始", SwingConstants.CENTER);
    private final DicePanel dicePanel = new DicePanel();
    private final JButton rollButton = new JButton("擲骰子");
    private final JButton resetButton = new JButton("重新開始");

    private final JLabel[] frequencyLabels = new JLabel[7];
    private final JProgressBar[] frequencyBars = new JProgressBar[7];

    private final DefaultListModel<Integer> history = new DefaultListModel<>();
    private final JList<Integer> historyList = new JList<>(history);

    // 動畫使用 Swing Timer，不會阻塞視窗
    private final Timer rollTimer;
    private int animationCount = 0;

    public exercise1_extended() {
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        JPanel mainPanel = new JPanel(new BorderLayout(12, 12));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        frame.setContentPane(mainPanel);

        infoLabel.setFont(new Font("SansSerif", Font.BOLD, 16));
        mainPanel.add(infoLabel, BorderLayout.NORTH);

        // 左側：骰子畫面與目前擲出的點數
        JPanel diceArea = new JPanel(new BorderLayout(6, 6));
        diceArea.setBorder(BorderFactory.createTitledBorder("骰子"));
        diceArea.add(dicePanel, BorderLayout.CENTER);
        resultLabel.setFont(new Font("SansSerif", Font.BOLD, 18));
        diceArea.add(resultLabel, BorderLayout.SOUTH);

        // 右側：各點數的出現次數及百分比
        JPanel statsPanel = new JPanel(new GridLayout(6, 1, 4, 5));
        statsPanel.setBorder(BorderFactory.createTitledBorder("點數統計"));
        for (int i = 1; i <= 6; i++) {
            JPanel row = new JPanel(new BorderLayout(6, 2));
            frequencyLabels[i] = new JLabel(i + " 點：0 次");
            frequencyLabels[i].setForeground(pointColor(i));

            // 0～1000 對應 0.0%～100.0%，精度為 0.1%
            frequencyBars[i] = new JProgressBar(0, 1000);
            frequencyBars[i].setStringPainted(true);
            frequencyBars[i].setString("0.0%");
            frequencyBars[i].setForeground(pointColor(i));

            row.add(frequencyLabels[i], BorderLayout.NORTH);
            row.add(frequencyBars[i], BorderLayout.CENTER);
            statsPanel.add(row);
        }

        JPanel centerPanel = new JPanel(new GridLayout(1, 2, 12, 0));
        centerPanel.add(diceArea);
        centerPanel.add(statsPanel);
        mainPanel.add(centerPanel, BorderLayout.CENTER);

        // 下方：最近 10 次紀錄與按鈕
        JPanel bottomPanel = new JPanel(new BorderLayout(8, 8));
        JPanel historyPanel = new JPanel(new BorderLayout());
        historyPanel.setBorder(BorderFactory.createTitledBorder("最近 10 次（最新在前）"));
        historyList.setLayoutOrientation(JList.HORIZONTAL_WRAP);
        historyList.setVisibleRowCount(1);
        historyList.setFixedCellWidth(47);
        historyList.setFixedCellHeight(28);
        historyList.setFocusable(false);
        historyList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index,
                    boolean isSelected, boolean cellHasFocus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(
                        list, value, index, isSelected, cellHasFocus);
                label.setHorizontalAlignment(SwingConstants.CENTER);
                label.setForeground(pointColor((Integer) value));
                return label;
            }
        });
        JScrollPane scroll = new JScrollPane(historyList);
        scroll.setPreferredSize(new Dimension(480, 45));
        historyPanel.add(scroll, BorderLayout.CENTER);
        bottomPanel.add(historyPanel, BorderLayout.CENTER);

        JPanel buttonPanel = new JPanel();
        buttonPanel.add(rollButton);
        buttonPanel.add(resetButton);
        bottomPanel.add(buttonPanel, BorderLayout.SOUTH);
        mainPanel.add(bottomPanel, BorderLayout.SOUTH);

        // 每 85 毫秒切換骰子，共 10 次，最後才記入統計
        rollTimer = new Timer(85, e -> {
            int point = random.nextInt(6) + 1;
            dicePanel.setPoint(point);
            animationCount++;
            if (animationCount >= 10) {
                ((Timer) e.getSource()).stop();
                recordRoll(point);
                rollButton.setEnabled(true);
            }
        });

        rollButton.addActionListener(e -> rollDice());
        resetButton.addActionListener(e -> resetDice());

        frame.setSize(660, 560);
        frame.setMinimumSize(new Dimension(590, 510));
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    // 統一管理顏色：1 點紅色、6 點深綠色，其他黑色
    private static Color pointColor(int point) {
        if (point == 1) {
            return Color.RED;
        } else if (point == 6) {
            return new Color(0, 128, 65);
        } else {
            return Color.BLACK;
        }
    }

    // 開始擲骰動畫
    private void rollDice() {
        rollButton.setEnabled(false);
        resultLabel.setText("擲骰中...");
        resultLabel.setForeground(Color.DARK_GRAY);
        animationCount = 0;
        rollTimer.start();
    }

    // 動畫結束後，這次結果只記錄一次
    private void recordRoll(int point) {
        count++;
        total += point;
        frequency[point]++;

        resultLabel.setText("擲出 " + point + " 點！");
        resultLabel.setForeground(pointColor(point));

        history.add(0, point);
        if (history.size() > 10) {
            history.remove(history.size() - 1);
        }
        updateStats();
    }

    private void updateStats() {
        double average = count == 0 ? 0.0 : (double) total / count;
        infoLabel.setText(String.format(Locale.US,
                "已擲 %d 次，總和 %d，平均 %.2f", count, total, average));

        for (int i = 1; i <= 6; i++) {
            double percentage = count == 0
                    ? 0.0 : frequency[i] * 100.0 / count;
            frequencyLabels[i].setText(i + " 點：" + frequency[i] + " 次");
            frequencyBars[i].setValue((int) Math.round(percentage * 10));
            frequencyBars[i].setString(String.format(Locale.US, "%.1f%%", percentage));
        }
    }

    private void resetDice() {
        rollTimer.stop(); // 若動畫尚未完成，直接取消並清除
        animationCount = 0;
        count = 0;
        total = 0;
        for (int i = 1; i <= 6; i++) {
            frequency[i] = 0;
        }
        history.clear();
        dicePanel.setPoint(0);
        resultLabel.setText("按下擲骰子開始");
        resultLabel.setForeground(Color.BLACK);
        rollButton.setEnabled(true);
        updateStats();
    }

    // 自訂 JPanel：使用 Java Graphics 繪製骰子，不需要外部圖片
    private static class DicePanel extends JPanel {
        private int point = 0;

        public DicePanel() {
            setPreferredSize(new Dimension(240, 240));
            setBackground(new Color(235, 238, 242));
        }

        public void setPoint(int point) {
            this.point = point;
            repaint(); // 通知 Swing 重新畫圖
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);

            int size = Math.min(210, Math.min(getWidth(), getHeight()) - 32);
            if (size <= 0) {
                g2.dispose();
                return;
            }
            int x = (getWidth() - size) / 2;
            int y = (getHeight() - size) / 2;

            // 畫出骰子的陰影、白色外框及邊線
            g2.setColor(new Color(205, 210, 218));
            g2.fillRoundRect(x + 4, y + 6, size, size, 28, 28);
            g2.setColor(Color.WHITE);
            g2.fillRoundRect(x, y, size, size, 28, 28);
            g2.setColor(new Color(75, 80, 90));
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect(x, y, size, size, 28, 28);

            int left = x + size / 4;
            int middle = x + size / 2;
            int right = x + size * 3 / 4;
            int top = y + size / 4;
            int center = y + size / 2;
            int bottom = y + size * 3 / 4;
            int diameter = Math.max(1, size / 7);
            g2.setColor(pointColor(point));

            // 根據點數畫出正確的骰子排列
            switch (point) {
                case 1:
                    drawDot(g2, middle, center, diameter);
                    break;
                case 2:
                    drawDot(g2, left, top, diameter);
                    drawDot(g2, right, bottom, diameter);
                    break;
                case 3:
                    drawDot(g2, left, top, diameter);
                    drawDot(g2, middle, center, diameter);
                    drawDot(g2, right, bottom, diameter);
                    break;
                case 4:
                    drawCorners(g2, left, right, top, bottom, diameter);
                    break;
                case 5:
                    drawCorners(g2, left, right, top, bottom, diameter);
                    drawDot(g2, middle, center, diameter);
                    break;
                case 6:
                    drawCorners(g2, left, right, top, bottom, diameter);
                    drawDot(g2, left, center, diameter);
                    drawDot(g2, right, center, diameter);
                    break;
                default:
                    // 起始及重設狀態：空白骰子
                    break;
            }
            g2.dispose();
        }

        private void drawDot(Graphics2D g, int x, int y, int diameter) {
            g.fillOval(x - diameter / 2, y - diameter / 2, diameter, diameter);
        }

        private void drawCorners(Graphics2D g, int left, int right,
                                 int top, int bottom, int diameter) {
            drawDot(g, left, top, diameter);
            drawDot(g, right, top, diameter);
            drawDot(g, left, bottom, diameter);
            drawDot(g, right, bottom, diameter);
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new exercise1_extended());
    }
}
