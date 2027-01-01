import java.net.*;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;

// Chapter 18 + W13：Socket、多執行緒、Observer、Command
public class DiceChatServer {
    static final int PORT = 2525;
    private static final Random random = new Random();
    private static final EventBus<ChatEvent> chatBus = new EventBus<>();
    private static final CommandRegistry registry = new CommandRegistry();
    private static Player waiting;
    private static int nextPlayerId, nextRoomId;

    public static void main(String[] args) {
        registry.register(new RollCommand());
        registry.register(new RestartCommand());
        registry.register(new SayCommand());
        registry.register(new HelpCommand());

        try (ServerSocket server = new ServerSocket(PORT)) {
            System.out.println("骰子聊天室伺服器已啟動，Port：" + PORT);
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
                resultA = "WIN"; resultB = "LOSE";
            } else if (sumA < sumB) {
                b.wins++;
                resultA = "LOSE"; resultB = "WIN";
            } else {
                ties++;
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
