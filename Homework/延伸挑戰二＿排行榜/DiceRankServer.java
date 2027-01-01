import java.net.*;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.nio.charset.StandardCharsets;

// Chapter 18 + W13：Socket、多執行緒、Observer、Command
public class DiceRankServer {
    static final int PORT = 2525;
    private static final Random random = new Random();
    private static final EventBus<ChatEvent> chatBus = new EventBus<>();
    private static final CommandRegistry registry = new CommandRegistry();
    private static final HashMap<String, Score> scores = new HashMap<>();
    private static final RankFormatterFactory rankFactory = new RankFormatterFactory();
    private static Player waiting;
    private static int nextPlayerId, nextRoomId;

    public static void main(String[] args) {
        registry.register(new RollCommand());
        registry.register(new RestartCommand());
        registry.register(new SayCommand());
        registry.register(new HelpCommand());
        rankFactory.register("text", TextFormatter::new);
        rankFactory.register("csv", CsvFormatter::new);
        rankFactory.register("html", HtmlFormatter::new);
        rankFactory.register("md", MarkdownFormatter::new);
        registry.register(new RankCommand());

        try (ServerSocket server = new ServerSocket(PORT)) {
            System.out.println("骰子排行榜伺服器已啟動，Port：" + PORT);
            try {
                System.out.println("本機 IP：" + InetAddress.getLocalHost().getHostAddress());
            } catch (UnknownHostException e) {
                System.out.println("無法取得本機 IP，可用 localhost 測試。");
            }
            while (true) {
                Socket socket = server.accept();
                new Thread(() -> serve(socket)).start();
            }
        } catch (IOException e) {
            System.out.println("伺服器錯誤：" + e.getMessage());
        }
    }

    // 每位玩家使用一條執行緒，持續接收文字指令
    private static void serve(Socket socket) {
        Player player = null;
        try (Socket s = socket;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(s.getInputStream(), "UTF-8"));
             PrintWriter out = new PrintWriter(
                     new OutputStreamWriter(s.getOutputStream(), "UTF-8"), true)) {
            s.setSoTimeout(10000);
            String hello = in.readLine();
            if (hello == null || !hello.startsWith("JOIN ")) {
                out.println("ERROR 請先使用 JOIN 暱稱");
                return;
            }
            String name = hello.substring(5).trim();
            if (name.isEmpty() || name.length() > 20 ||
                    name.codePoints().anyMatch(Character::isISOControl)) {
                out.println("ERROR 暱稱須為 1～20 字元");
                return;
            }
            s.setSoTimeout(0);
            player = new Player(s, out);
            join(player, name);
            String command;
            while ((command = in.readLine()) != null) {
                if (command.equals("BYE")) break;
                // Command：不再將所有功能塞進 serve() 的 if-else
                dispatch(player, command);
            }
        } catch (IOException e) {
            System.out.println("連線結束：" + e.getMessage());
        } finally {
            if (player != null) leave(player);
        }
    }

    // synchronized：保護配對狀態、聊天訂閱與指令執行順序
    private static synchronized void join(Player p, String nickname) {
        p.name = nickname + "#" + (++nextPlayerId);
        scores.put(p.name, new Score(p.name));
        p.send("WELCOME " + p.name);

        // Observer：每個連線的 PrintWriter 透過方法參考訂閱聊天室
        p.unsubscribe = chatBus.subscribe(event -> p.send(event.toWire()));
        chatBus.publish(ChatEvent.system(p.name + " 加入聊天室（線上 "
                + chatBus.size() + " 人）"));
        System.out.println(p.name + " 加入，線上 " + chatBus.size() + " 人");
        pair(p);
    }

    private static void pair(Player p) {
        if (waiting == null) {
            waiting = p;
            p.send("WAITING");
        } else {
            Room room = new Room(waiting, p);
            waiting.room = room;
            p.room = room;
            waiting = null;
            room.start();
        }
    }

    private static synchronized void dispatch(Player p, String line) {
        registry.dispatch(p, line);
    }

    private static synchronized void leave(Player p) {
        // 玩家離線就取消訂閱，後續廣播不再寫入已斷線的 PrintWriter
        if (p.unsubscribe != null) p.unsubscribe.run();
        if (waiting == p) waiting = null;
        if (p.room != null) {
            Player other = p.room.other(p);
            p.room = null;
            other.room = null;
            other.send("LEFT");
            // 對手仍可聊天，並重新等候下一個玩家
            if (!other.socket.isClosed()) pair(other);
        }
        chatBus.publish(ChatEvent.system(p.name + " 離開聊天室（線上 "
                + chatBus.size() + " 人）"));
        System.out.println(p.name + " 離開，線上 " + chatBus.size() + " 人");
    }

    // ===== W13 Observer：事件匯流排 =====
    static final class EventBus<T> {
        private final List<Consumer<T>> subscribers = new ArrayList<>();

        synchronized Runnable subscribe(Consumer<T> subscriber) {
            subscribers.add(subscriber);
            // 回傳取消訂閱的動作，避免失去 lambda 的參考
            return () -> {
                synchronized (EventBus.this) {
                    subscribers.remove(subscriber);
                }
            };
        }

        void publish(T event) {
            List<Consumer<T>> snapshot;
            synchronized (this) {
                snapshot = new ArrayList<>(subscribers);
            }
            for (Consumer<T> subscriber : snapshot) {
                try {
                    subscriber.accept(event);
                } catch (RuntimeException e) {
                    // 一個觀察者發生問題，不應影響下一個觀察者
                    System.out.println("廣播失敗：" + e.getMessage());
                }
            }
        }

        synchronized int size() {
            return subscribers.size();
        }
    }

    // 事件本身帶有發話者與內容，避免只有「發生變動」的通知
    static final class ChatEvent {
        final String sender, text;
        final boolean system;
        ChatEvent(String sender, String text, boolean system) {
            this.sender = sender;
            this.text = text;
            this.system = system;
        }
        static ChatEvent said(String sender, String text) {
            return new ChatEvent(sender, text, false);
        }
        static ChatEvent system(String text) {
            return new ChatEvent("", text, true);
        }
        String toWire() {
            return system ? "SYSTEM " + text : "CHAT " + sender + "：" + text;
        }
    }

    // ===== W13 Command：一個指令對應一個類別 =====
    private interface Command {
        String name();
        String description();
        void execute(Player p, String arg);
    }

    private static class CommandRegistry {
        private final Map<String, Command> commands = new LinkedHashMap<>();
        void register(Command command) {
            commands.put(command.name(), command);
        }
        void dispatch(Player p, String line) {
            String[] tokens = line.trim().split(" ", 2);
            Command command = commands.get(tokens[0]);
            if (command == null) {
                p.send("ERROR 未知指令：" + tokens[0] + "，可輸入 HELP");
                return;
            }
            command.execute(p, tokens.length == 2 ? tokens[1].trim() : "");
        }
        String help() {
            StringJoiner result = new StringJoiner("；");
            for (Command command : commands.values()) {
                result.add(command.name() + " — " + command.description());
            }
            return result.toString();
        }
    }

    private static class SayCommand implements Command {
        public String name() { return "SAY"; }
        public String description() { return "傳送聊天室文字"; }
        public void execute(Player p, String arg) {
            if (arg.isEmpty() || arg.length() > 300) {
                p.send("ERROR 訊息須為 1～300 字元");
                return;
            }
            // 廣播到所有房間的玩家，包括等待中的玩家及發話者自己
            chatBus.publish(ChatEvent.said(p.name, arg));
        }
    }

    private static class RollCommand implements Command {
        public String name() { return "ROLL"; }
        public String description() { return "擲骰子"; }
        public void execute(Player p, String arg) {
            if (p.room == null) p.send("WAITING");
            else if (arg.equals(String.valueOf(p.room.id))) p.room.roll(p);
            // 房間編號避免對手離線重新配對時，舊的擲骰指令進入新房間
        }
    }

    private static class RestartCommand implements Command {
        public String name() { return "RESTART"; }
        public String description() { return "再戰一場"; }
        public void execute(Player p, String arg) {
            if (p.room == null) p.send("WAITING");
            else if (arg.equals(String.valueOf(p.room.id))) p.room.restart(p);
        }
    }

    private static class HelpCommand implements Command {
        public String name() { return "HELP"; }
        public String description() { return "顯示所有指令"; }
        public void execute(Player p, String arg) {
            p.send("SYSTEM " + registry.help());
        }
    }

    // ===== 排行榜：HashMap 儲存伺服器本次啟動期間的累計戰績 =====
    private static final class Score {
        final String name;
        int wins, losses, ties;
        Score(String name) { this.name = name; }
    }

    private static List<Score> topThree() {
        List<Score> list = new ArrayList<>(scores.values());
        // 勝場多者優先；同勝場比敗場少；仍相同則依暱稱排序
        list.sort(Comparator.comparingInt((Score s) -> s.wins).reversed()
                .thenComparingInt(s -> s.losses).thenComparing(s -> s.name));
        return new ArrayList<>(list.subList(0, Math.min(3, list.size())));
    }

    // ===== W13 Factory Method：各格式實作共同介面 =====
    interface RankFormatter {
        String render(List<Score> top);
        String description();
    }

    static final class RankFormatterFactory {
        private final Map<String, Supplier<RankFormatter>> creators = new LinkedHashMap<>();

        void register(String format, Supplier<RankFormatter> creator) {
            creators.put(format, creator);
        }

        RankFormatter create(String format) {
            Supplier<RankFormatter> creator = creators.get(format);
            return creator == null ? null : creator.get();
        }

        String formats() { return String.join("|", creators.keySet()); }
    }

    private static final class TextFormatter implements RankFormatter {
        public String description() { return "純文字"; }
        public String render(List<Score> top) {
            StringBuilder out = new StringBuilder("前三名排行榜（累計單局）\n");
            for (int i = 0; i < top.size(); i++) {
                Score s = top.get(i);
                out.append(i + 1).append(". ").append(s.name)
                   .append("　勝 ").append(s.wins).append("　敗 ").append(s.losses)
                   .append("　和 ").append(s.ties).append("\n");
            }
            return out.toString();
        }
    }

    private static final class CsvFormatter implements RankFormatter {
        public String description() { return "CSV 試算表"; }
        public String render(List<Score> top) {
            StringBuilder out = new StringBuilder("排名,玩家,勝,敗,和\r\n");
            for (int i = 0; i < top.size(); i++) {
                Score s = top.get(i);
                out.append(i + 1).append(",").append(csvCell(s.name))
                   .append(",").append(s.wins).append(",").append(s.losses)
                   .append(",").append(s.ties).append("\r\n");
            }
            return out.toString();
        }
        private String csvCell(String value) {
            // 避免暱稱被 Excel 解讀成公式；引號加倍符合 CSV 規則
            if (!value.isEmpty() && "=+-@".indexOf(value.charAt(0)) >= 0)
                value = "'" + value;
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
    }

    private static final class HtmlFormatter implements RankFormatter {
        public String description() { return "HTML 網頁"; }
        public String render(List<Score> top) {
            StringBuilder out = new StringBuilder("<!doctype html>\n<html lang=\"zh-Hant\"><head>"
                    + "<meta charset=\"UTF-8\"><title>骰子排行榜</title>"
                    + "<style>body{font-family:sans-serif;padding:24px}table{border-collapse:collapse}"
                    + "th,td{padding:12px;border:1px solid #aaa}th{background:#eee}</style>"
                    + "</head><body><h1>前三名排行榜</h1><p>累計單局勝敗和</p>"
                    + "<table><thead><tr><th>排名</th><th>玩家</th><th>勝</th><th>敗</th><th>和</th></tr></thead><tbody>\n");
            for (int i = 0; i < top.size(); i++) {
                Score s = top.get(i);
                out.append("<tr><td>").append(i + 1).append("</td><td>")
                   .append(escape(s.name)).append("</td><td>").append(s.wins)
                   .append("</td><td>").append(s.losses).append("</td><td>")
                   .append(s.ties).append("</td></tr>\n");
            }
            return out.append("</tbody></table></body></html>").toString();
        }
        private String escape(String text) {
            return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    .replace("\"", "&quot;").replace("'", "&#39;");
        }
    }

    // 講義第 64 頁延伸：新增 Markdown 只需一個類別及一行 register
    private static final class MarkdownFormatter implements RankFormatter {
        public String description() { return "Markdown 清單"; }
        public String render(List<Score> top) {
            StringBuilder out = new StringBuilder("# 前三名排行榜\n");
            for (int i = 0; i < top.size(); i++) {
                Score s = top.get(i);
                String name = s.name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                        .replace("\\", "\\\\").replace("*", "\\*").replace("_", "\\_")
                        .replace("[", "\\[").replace("]", "\\]").replace("`", "\\`");
                out.append(i + 1).append(". ").append(name).append(" — ").append(s.wins)
                   .append(" 勝 ").append(s.losses).append(" 敗 ").append(s.ties).append(" 和\n");
            }
            return out.toString();
        }
    }

    private static class RankCommand implements Command {
        public String name() { return "RANK"; }
        public String description() { return "查詢前三名 [" + rankFactory.formats() + "]"; }
        public void execute(Player p, String arg) {
            String format = arg.isEmpty() ? "text" : arg.toLowerCase(Locale.ROOT);
            RankFormatter formatter = rankFactory.create(format);
            if (formatter == null) {
                p.send("ERROR 不支援的排行榜格式：" + format);
                return;
            }
            String result = formatter.render(topThree());
            // 原有 TCP 協定一行一則訊息；Base64 封裝多行格式，避免拆錯訊息
            String encoded = Base64.getEncoder().encodeToString(result.getBytes(StandardCharsets.UTF_8));
            p.send("RANK " + format + " " + encoded);
        }
    }

    private static class Player {
        final Socket socket;
        final PrintWriter out;
        String name;
        Runnable unsubscribe;
        Room room;
        boolean rolled, restartReady;
        int wins;
        Player(Socket socket, PrintWriter out) {
            this.socket = socket;
            this.out = out;
        }
        void send(String message) {
            out.println(message);
            // PrintWriter 不會直接拋 IOException，因此主動檢查
            if (out.checkError()) {
                try { socket.close(); } catch (IOException ignored) {}
            }
        }
    }

    // 每兩位玩家成立一個獨立房間
    private static class Room {
        final Player a, b;
        final int id = ++nextRoomId;
        int ties;
        boolean finished;
        Room(Player a, Player b) {
            this.a = a;
            this.b = b;
        }
        Player other(Player p) {
            return p == a ? b : a;
        }
        void start() {
            a.wins = b.wins = ties = 0;
            a.rolled = b.rolled = false;
            a.restartReady = b.restartReady = false;
            finished = false;
            a.send("START," + id);
            b.send("START," + id);
        }
        void roll(Player p) {
            if (finished || p.rolled) return;
            p.rolled = true;

            // 必須等到雙方都按下擲骰按鈕，才產生真正結果
            if (!a.rolled || !b.rolled) {
                p.send("PENDING");
                other(p).send("OPPONENT_READY");
                return;
            }

            int a1 = dice(), a2 = dice(), b1 = dice(), b2 = dice();
            int sumA = a1 + a2;
            int sumB = b1 + b2;
            String resultA, resultB;
            if (sumA > sumB) {
                a.wins++;
                scores.get(a.name).wins++;
                scores.get(b.name).losses++;
                resultA = "WIN"; resultB = "LOSE";
            } else if (sumA < sumB) {
                b.wins++;
                scores.get(b.name).wins++;
                scores.get(a.name).losses++;
                resultA = "LOSE"; resultB = "WIN";
            } else {
                ties++;
                scores.get(a.name).ties++;
                scores.get(b.name).ties++;
                resultA = resultB = "TIE";
            }

            // 先取得三勝者贏得整場，平手不計勝場
            finished = a.wins == 3 || b.wins == 3;
            a.rolled = b.rolled = false;
            sendResult(a, a1, a2, b1, b2, resultA);
            sendResult(b, b1, b2, a1, a2, resultB);
        }
        void sendResult(Player p, int d1, int d2, int o1, int o2, String result) {
            // RESULT,自己的兩顆,對手的兩顆,單局結果,勝,敗,和,是否結束
            p.send("RESULT," + d1 + "," + d2 + "," + o1 + "," + o2 + ","
                    + result + "," + p.wins + "," + other(p).wins + ","
                    + ties + "," + finished);
        }
        void restart(Player p) {
            if (!finished || p.restartReady) return;
            p.restartReady = true;
            if (a.restartReady && b.restartReady) {
                start();
            } else {
                p.send("REMATCH_WAIT");
                other(p).send("OPPONENT_REMATCH");
            }
        }
    }

    private static int dice() {
        return random.nextInt(6) + 1;
    }
}
