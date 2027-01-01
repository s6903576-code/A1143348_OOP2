import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.util.Random;
import java.util.Locale;
import java.util.Arrays;
import java.util.List;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Chapter 18：Socket + SwingWorker + Swing GUI
public class DiceRankClient extends JFrame {
    private final JLabel status = new JLabel("正在連線...", SwingConstants.CENTER);
    private final JLabel score = new JLabel("勝 0　敗 0　和 0", SwingConstants.CENTER);
    private final JLabel connection = new JLabel("", SwingConstants.CENTER);
    private final JLabel stats = new JLabel("骰子數 0　總和 0　平均 0.00");
    private final JLabel[] faceLabels = new JLabel[7];
    private final JProgressBar[] bars = new JProgressBar[7];
    private final DicePanel[] dice = new DicePanel[4];
    private final JLabel mySum = new JLabel("總和：--", SwingConstants.CENTER);
    private final JLabel otherSum = new JLabel("總和：--", SwingConstants.CENTER);
    private final JButton roll = new JButton("擲骰子");
    private final JButton restart = new JButton("再戰一場");
    private final JTextArea history = new JTextArea(5, 40);
    // 聊天室元件與背景傳送佇列
    private final JTextArea chatLog = new JTextArea();
    private final JTextField chatInput = new JTextField();
    private final JButton chatSend = new JButton("傳送");
    private final JButton help = new JButton("指令說明");
    private final JButton rankButton = new JButton("前三名排行榜");
    private JDialog rankDialog;
    private final JTextArea rankPreview = new JTextArea(12, 48);
    private final JComboBox<String> rankFormat = new JComboBox<>(new String[]{"text", "csv", "html", "md"});
    private final JButton rankRefresh = new JButton("更新");
    private final JButton rankSave = new JButton("匯出檔案");
    private String rankContent = "", rankContentFormat = "";
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private String roomId = "";
    private final Random animationRandom = new Random();
    private final int[] frequency = new int[7];
    private int count, total, rounds;
    private volatile Socket socket;
    private volatile PrintWriter out;
    private Timer animation;
    private boolean disconnected;
    private boolean partnerReady;
    private boolean partnerRematch;
    private boolean matchFinished;
    private boolean closing;

    public DiceRankClient(String host, String nickname) {
        super("網路骰子對戰｜聊天室與排行榜");
        JPanel root = new JPanel(new BorderLayout(12, 12));
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        setContentPane(root);

        JPanel top = new JPanel(new GridLayout(3, 1, 4, 4));
        connection.setText("伺服器：" + host + "　Port：2525　暱稱：" + nickname);
        score.setFont(new Font("SansSerif", Font.BOLD, 24));
        status.setFont(new Font("SansSerif", Font.BOLD, 16));
        top.add(connection);
        top.add(score);
        top.add(status);
        root.add(top, BorderLayout.NORTH);

        // 保留之前的 Graphics 骰面，改為兩位玩家各兩顆
        for (int i = 0; i < dice.length; i++) dice[i] = new DicePanel();
        JPanel board = new JPanel(new GridLayout(2, 1, 8, 8));
        board.add(playerPanel("你的骰子", dice[0], dice[1], mySum));
        board.add(playerPanel("對手骰子", dice[2], dice[3], otherSum));

        JPanel distribution = new JPanel(new GridLayout(7, 1, 4, 4));
        distribution.setBorder(BorderFactory.createTitledBorder("你的點數統計"));
        distribution.add(stats);
        for (int i = 1; i <= 6; i++) {
            JPanel row = new JPanel(new BorderLayout(5, 2));
            faceLabels[i] = new JLabel(i + " 點：0 次");
            faceLabels[i].setForeground(pointColor(i));
            bars[i] = new JProgressBar(0, 1000);
            bars[i].setForeground(pointColor(i));
            bars[i].setStringPainted(true);
            bars[i].setString("0.0%");
            row.add(faceLabels[i], BorderLayout.NORTH);
            row.add(bars[i], BorderLayout.CENTER);
            distribution.add(row);
        }
        JPanel center = new JPanel(new GridLayout(1, 2, 12, 0));
        center.add(board);
        center.add(distribution);
        // 左側是原有的骰子遊戲，右側新增即時聊天室
        JPanel chatPanel = new JPanel(new BorderLayout(6, 6));
        chatPanel.setBorder(BorderFactory.createTitledBorder("全伺服器聊天室"));
        chatLog.setEditable(false);
        chatLog.setLineWrap(true);
        chatLog.setWrapStyleWord(true);
        chatLog.setFont(new Font("SansSerif", Font.PLAIN, 14));
        JScrollPane chatScroll = new JScrollPane(chatLog);
        chatPanel.add(chatScroll, BorderLayout.CENTER);
        JPanel chatBottom = new JPanel(new BorderLayout(5, 5));
        chatBottom.add(chatInput, BorderLayout.CENTER);
        chatBottom.add(chatSend, BorderLayout.EAST);
        JPanel tools = new JPanel(new GridLayout(1, 2, 5, 0));
        tools.add(help);
        tools.add(rankButton);
        chatBottom.add(tools, BorderLayout.SOUTH);
        rankButton.setEnabled(false);
        rankButton.addActionListener(e -> openRank());
        chatPanel.add(chatBottom, BorderLayout.SOUTH);
        chatPanel.setPreferredSize(new Dimension(335, 350));
        chatInput.setEnabled(false);
        chatSend.setEnabled(false);
        help.setEnabled(false);
        chatSend.addActionListener(e -> sendChat());
        chatInput.addActionListener(e -> sendChat());
        help.addActionListener(e -> send("HELP"));

        root.add(center, BorderLayout.CENTER);
        root.add(chatPanel, BorderLayout.EAST);

        history.setEditable(false);
        history.setLineWrap(true);
        JPanel bottom = new JPanel(new BorderLayout(8, 8));
        JScrollPane scroll = new JScrollPane(history);
        scroll.setBorder(BorderFactory.createTitledBorder("最近 10 局對戰紀錄"));
        bottom.add(scroll, BorderLayout.CENTER);
        JPanel buttons = new JPanel();
        roll.setEnabled(false);
        restart.setEnabled(false);
        buttons.add(roll);
        buttons.add(restart);
        bottom.add(buttons, BorderLayout.SOUTH);
        root.add(bottom, BorderLayout.SOUTH);

        roll.addActionListener(e -> {
            roll.setEnabled(false);
            status.setText("已送出請求，等待本局結果...");
            partnerReady = false;
            send("ROLL " + roomId);
        });
        restart.addActionListener(e -> {
            restart.setEnabled(false);
            status.setText("等待對手同意再戰...");
            send("RESTART " + roomId);
        });
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                closing = true;
                // 關閉 Socket 會讓伺服器的 readLine() 結束
                closeSocket();
                sender.shutdownNow();
            }
        });
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1140, 680);
        setMinimumSize(new Dimension(1020, 620));
        setLocationRelativeTo(null);
        connect(host, nickname);
    }

    private JPanel playerPanel(String name, DicePanel first, DicePanel second, JLabel sum) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(BorderFactory.createTitledBorder(name));
        JPanel faces = new JPanel(new GridLayout(1, 2, 6, 0));
        faces.add(first);
        faces.add(second);
        panel.add(faces, BorderLayout.CENTER);
        panel.add(sum, BorderLayout.SOUTH);
        return panel;
    }

    // SwingWorker：連線及 readLine() 在背景執行緒進行
    private void connect(String host, String nickname) {
        new SwingWorker<Void, String>() {
            @Override protected Void doInBackground() throws Exception {
                try (Socket s = new Socket()) {
                    socket = s;
                    InetAddress address = InetAddress.getByName(host);
                    s.connect(new InetSocketAddress(address, 2525), 5000);
                    try (BufferedReader in = new BufferedReader(
                            new InputStreamReader(s.getInputStream(), "UTF-8"));
                         PrintWriter writer = new PrintWriter(
                            new OutputStreamWriter(s.getOutputStream(), "UTF-8"), true)) {
                        // JOIN 指令：先註冊暱稱，再開始持續接收伺服器資料
                        writer.println("JOIN " + nickname);
                        out = writer;
                        String line;
                        while ((line = in.readLine()) != null) {
                            publish(line);
                        }
                    }
                } finally {
                    out = null;
                }
                return null;
            }
            // process() 在 Swing 的事件執行緒更新 GUI
            @Override protected void process(List<String> messages) {
                for (String line : messages) {
                    if (!disconnected) receive(line);
                }
            }
            @Override protected void done() {
                if (!closing && !disconnected) {
                    try {
                        get();
                        disconnect("連線已結束，請重新開啟遊戲。");
                    } catch (Exception e) {
                        disconnect("連線失敗或中斷，請確認伺服器已啟動。");
                    }
                }
            }
        }.execute();
    }

    // 單執行緒背景佇列依照使用者的操作順序傳送指令
    private void send(String command) {
        if (disconnected || closing) return;
        sender.execute(() -> {
            PrintWriter writer = out;
            if (writer != null) {
                writer.println(command);
                if (!writer.checkError()) return;
            }
            SwingUtilities.invokeLater(() -> {
                if (!disconnected && !closing) disconnect("傳送失敗，請重新開啟遊戲。");
            });
        });
    }

    private void sendChat() {
        String text = chatInput.getText().trim();
        if (text.isEmpty()) return;
        if (text.length() > 300) {
            appendChat("[系統] 訊息最多 300 字元。");
            return;
        }
        // 依照 Chapter 18 第 44 頁規定，送出 SAY + 文字
        send("SAY " + text);
        chatInput.setText("");
        chatInput.requestFocusInWindow();
    }

    private void appendChat(String text) {
        chatLog.append(text + "\n");
        chatLog.setCaretPosition(chatLog.getDocument().getLength());
    }

    private void openRank() {
        if (rankDialog == null) {
            rankDialog = new JDialog(this, "全伺服器前三名排行榜", false);
            rankDialog.setDefaultCloseOperation(JDialog.HIDE_ON_CLOSE);
            rankPreview.setEditable(false);
            rankPreview.setFont(new Font("SansSerif", Font.PLAIN, 16));
            JPanel controls = new JPanel();
            controls.add(new JLabel("格式："));
            controls.add(rankFormat);
            controls.add(rankRefresh);
            controls.add(rankSave);
            rankDialog.add(new JLabel("依累計單局勝場排序；同勝場比敗場，再比暱稱",
                    SwingConstants.CENTER), BorderLayout.NORTH);
            rankDialog.add(new JScrollPane(rankPreview), BorderLayout.CENTER);
            rankDialog.add(controls, BorderLayout.SOUTH);
            rankRefresh.addActionListener(e -> requestRank());
            rankFormat.addActionListener(e -> requestRank());
            rankSave.addActionListener(e -> exportRank());
            rankDialog.pack();
        }
        rankDialog.setLocationRelativeTo(this);
        rankDialog.setVisible(true);
        requestRank();
    }

    private void requestRank() {
        if (disconnected) return;
        rankSave.setEnabled(false);
        rankContent = "";
        rankContentFormat = "";
        rankPreview.setText("正在向伺服器查詢...");
        send("RANK " + rankFormat.getSelectedItem());
    }

    private void receiveRank(String line) {
        String[] parts = line.split(" ", 3);
        if (parts.length != 3 || !parts[1].equals(rankFormat.getSelectedItem())) return;
        try {
            rankContent = new String(Base64.getDecoder().decode(parts[2]), StandardCharsets.UTF_8);
            rankContentFormat = parts[1];
            rankPreview.setText(rankContent);
            rankPreview.setCaretPosition(0);
            rankSave.setEnabled(true);
        } catch (IllegalArgumentException e) {
            rankPreview.setText("排行榜資料格式錯誤");
        }
    }

    private void exportRank() {
        if (rankContentFormat.isEmpty()) return;
        String extension = "text".equals(rankContentFormat) ? "txt" : rankContentFormat;
        JFileChooser picker = new JFileChooser();
        picker.setSelectedFile(new File("dice-ranking." + extension));
        if (picker.showSaveDialog(rankDialog) != JFileChooser.APPROVE_OPTION) return;
        File file = picker.getSelectedFile();
        if (file.exists() && JOptionPane.showConfirmDialog(rankDialog,
                "檔案已存在，是否覆蓋？", "確認", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        try {
            // CSV 加 UTF-8 BOM，方便 Excel 正確辨識中文字
            String content = "csv".equals(rankContentFormat) ? "\uFEFF" + rankContent : rankContent;
            Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
            JOptionPane.showMessageDialog(rankDialog, "已匯出：" + file.getName());
        } catch (IOException e) {
            JOptionPane.showMessageDialog(rankDialog, "匯出失敗：" + e.getMessage());
        }
    }

    private void receive(String line) {
        if (line.startsWith("RANK ")) {
            receiveRank(line);
            return;
        }
        // 先分辨聊天與遊戲資料，避免聊天內容有逗號時被錯誤切割
        if (line.startsWith("WELCOME ")) {
            setTitle("網路骰子對戰｜" + line.substring(8));
            appendChat("[系統] 已連線，你的名稱是 " + line.substring(8));
            chatInput.setEnabled(true);
            chatSend.setEnabled(true);
            help.setEnabled(true);
            rankButton.setEnabled(true);
            return;
        }
        if (line.startsWith("CHAT ")) {
            appendChat(line.substring(5));
            return;
        }
        if (line.startsWith("SYSTEM ")) {
            appendChat("[系統] " + line.substring(7));
            return;
        }
        if (line.startsWith("ERROR ")) {
            appendChat("[錯誤] " + line.substring(6));
            return;
        }
        String[] message = line.split(",");
        switch (message[0]) {
            case "WAITING":
                roomId = "";
                roll.setEnabled(false);
                restart.setEnabled(false);
                status.setText("已連線，等待第二位玩家...");
                break;
            case "START":
                roomId = message[1];
                resetGame();
                status.setText("配對成功！雙方按擲骰子開始。");
                break;
            case "PENDING":
                status.setText("你已準備，等待對手擲骰...");
                break;
            case "OPPONENT_READY":
                partnerReady = true;
                if (animation == null || !animation.isRunning())
                    status.setText("對手已準備，輪到你按擲骰子！");
                break;
            case "RESULT":
                partnerReady = false;
                partnerRematch = false;
                animate(message);
                if (rankDialog != null && rankDialog.isVisible()) requestRank();
                break;
            case "REMATCH_WAIT":
                status.setText("等待對手同意再戰...");
                break;
            case "OPPONENT_REMATCH":
                partnerRematch = true;
                if (animation == null || !animation.isRunning())
                    status.setText("對手想再戰，按「再戰一場」！");
                break;
            case "LEFT":
                if (animation != null) animation.stop();
                roomId = "";
                roll.setEnabled(false);
                restart.setEnabled(false);
                appendChat("[系統] 對手離開，仍可使用聊天室，等待重新配對。");
                status.setText("對手已離開，等待配對...");
                break;
            default:
                status.setText("收到未知訊息：" + line);
        }
    }

    private void resetGame() {
        if (animation != null) animation.stop();
        for (DicePanel d : dice) d.setPoint(0);
        mySum.setText("總和：--");
        otherSum.setText("總和：--");
        score.setText("勝 0　敗 0　和 0");
        count = total = rounds = 0;
        Arrays.fill(frequency, 0);
        history.setText("");
        updateStats();
        partnerReady = partnerRematch = matchFinished = false;
        roll.setEnabled(true);
        restart.setEnabled(false);
    }

    // Timer 只用來顯示動畫，最後的真實點數以伺服器傳來的資料為準
    private void animate(String[] result) {
        roll.setEnabled(false);
        restart.setEnabled(false);
        status.setText("骰子滾動中...");
        mySum.setText("總和：--");
        otherSum.setText("總和：--");
        final int[] tick = {0};
        animation = new Timer(70, e -> {
            for (DicePanel d : dice) d.setPoint(animationRandom.nextInt(6) + 1);
            if (++tick[0] >= 10) {
                ((Timer) e.getSource()).stop();
                showResult(result);
            }
        });
        animation.start();
    }

    private void showResult(String[] r) {
        int[] value = new int[4];
        for (int i = 0; i < 4; i++) {
            value[i] = Integer.parseInt(r[i + 1]);
            dice[i].setPoint(value[i]);
        }
        int my = value[0] + value[1], other = value[2] + value[3];
        mySum.setText("總和：" + my);
        otherSum.setText("總和：" + other);
        int wins = Integer.parseInt(r[6]), losses = Integer.parseInt(r[7]);
        int ties = Integer.parseInt(r[8]);
        score.setText("勝 " + wins + "　敗 " + losses + "　和 " + ties);

        count += 2; // 每局自己的兩顆骰子納入統計
        total += my;
        frequency[value[0]]++;
        frequency[value[1]]++;
        updateStats();
        String outcome = r[5].equals("WIN") ? "勝" :
                         r[5].equals("LOSE") ? "敗" : "平手";
        history.insert("第 " + (++rounds) + " 局：" + my + " : " + other
                       + "　" + outcome + "\n", 0);
        if (rounds > 10) {
            String[] lines = history.getText().split("\n");
            StringBuilder latest = new StringBuilder();
            for (int i = 0; i < Math.min(10, lines.length); i++)
                latest.append(lines[i]).append("\n");
            history.setText(latest.toString());
        }
        history.setCaretPosition(0);
        matchFinished = Boolean.parseBoolean(r[9]);
        if (matchFinished) {
            String finalText = wins == 3 ? "你取得三勝，贏得整場！" : "對手取得三勝，下次加油！";
            status.setText(finalText + (partnerRematch ? " 對手想再戰。" : ""));
            restart.setEnabled(true);
        } else {
            status.setText("本局：" + outcome + "　" + my + " : " + other
                           + (partnerReady ? "　對手已準備下一局" : ""));
            roll.setEnabled(true);
        }
    }

    private void updateStats() {
        double average = count == 0 ? 0.0 : (double) total / count;
        stats.setText(String.format(Locale.US, "骰子數 %d　總和 %d　平均 %.2f",
                count, total, average));
        for (int i = 1; i <= 6; i++) {
            double percent = count == 0 ? 0.0 : frequency[i] * 100.0 / count;
            faceLabels[i].setText(i + " 點：" + frequency[i] + " 次");
            bars[i].setValue((int) Math.round(percent * 10));
            bars[i].setString(String.format(Locale.US, "%.1f%%", percent));
        }
    }

    private void disconnect(String reason) {
        disconnected = true;
        if (animation != null) animation.stop();
        roll.setEnabled(false);
        restart.setEnabled(false);
        status.setText(reason);
        appendChat("[系統] " + reason);
        chatInput.setEnabled(false);
        chatSend.setEnabled(false);
        help.setEnabled(false);
        rankButton.setEnabled(false);
        rankRefresh.setEnabled(false);
        rankFormat.setEnabled(false);
        sender.shutdownNow();
        closeSocket();
    }

    private void closeSocket() {
        Socket s = socket;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private static Color pointColor(int point) {
        if (point == 1) return Color.RED;
        if (point == 6) return new Color(0, 128, 65);
        return Color.BLACK;
    }

    // 直接沿用單人骰子模擬器的 Graphics 繪圖程式
    private static class DicePanel extends JPanel {
        private int point = 0;

        public DicePanel() {
            setPreferredSize(new Dimension(108, 108));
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

            int size = Math.min(130, Math.min(getWidth(), getHeight()) - 14);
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
        SwingUtilities.invokeLater(() -> {
            JTextField host = new JTextField(args.length > 0 ? args[0] : "127.0.0.1");
            JTextField nickname = new JTextField(args.length > 1 ? args[1] : "玩家");
            JPanel form = new JPanel(new GridLayout(2, 2, 6, 6));
            form.add(new JLabel("伺服器 IP / 主機名稱："));
            form.add(host);
            form.add(new JLabel("暱稱："));
            form.add(nickname);
            while (JOptionPane.showConfirmDialog(null, form, "連線至骰子聊天室",
                    JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                String h = host.getText().trim();
                String n = nickname.getText().trim();
                if (!h.isEmpty() && !n.isEmpty() && n.length() <= 20 &&
                        !n.codePoints().anyMatch(Character::isISOControl)) {
                    new DiceRankClient(h, n).setVisible(true);
                    return;
                }
                JOptionPane.showMessageDialog(null, "請輸入主機與 1～20 字元的暱稱。");
            }
        });
    }
}
