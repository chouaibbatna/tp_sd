package org.example;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Pop3Server {
    private static final int PORT = 110;
    private static ServerSocket serverSocket;
    private static volatile boolean running = false;
    private static ServerGUI gui;

    public static void main(String[] args) {
        gui = new ServerGUI("POP3 Server", PORT);
        gui.setController(new ServerGUI.ServerController() {
            @Override
            public void onStart() { startServer(); }
            @Override
            public void onStop() { stopServer(); }
        });
    }

    private static void startServer() {
        try {
            serverSocket = new ServerSocket(PORT);
            running = true;
            gui.setServerRunning(true);
            gui.log("POP3 Server started on port " + PORT);

            while (running) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    String clientAddr = clientSocket.getInetAddress().getHostAddress();
                    gui.log("Connection from " + clientAddr);
                    gui.clientConnected(clientAddr);
                    new Pop3Session(clientSocket, gui, clientAddr).start();
                } catch (SocketException e) {
                    if (!running) break;
                    throw e;
                }
            }
        } catch (IOException e) {
            if (running) e.printStackTrace();
        } finally {
            running = false;
            gui.setServerRunning(false);
        }
    }

    private static void stopServer() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}

class Pop3Session extends Thread {
    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private String username;
    private File userDir;
    private List<File> emails;
    private boolean authenticated;
    private List<Boolean> deletionFlags;
    private ServerGUI gui;
    private String clientAddr;

    // POP3-04 FIX: Global lock registry to prevent concurrent access to same maildrop (RFC 1939 §8)
    private static final ConcurrentHashMap<String, Boolean> mailboxLocks = new ConcurrentHashMap<>();

    public Pop3Session(Socket socket, ServerGUI gui, String clientAddr) {
        this.socket = socket;
        this.gui = gui;
        this.clientAddr = clientAddr;
        this.authenticated = false;
    }

    @Override
    public void run() {
        try {
            in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);

            out.println("+OK POP3 server ready");

            String line;
            while ((line = in.readLine()) != null) {
                gui.log("C: " + line);
                String[] parts = line.split(" ", 2);
                String command = parts[0].toUpperCase();
                String argument = parts.length > 1 ? parts[1] : "";

                switch (command) {
                    case "USER":
                        handleUser(argument);
                        break;
                    case "PASS":
                        handlePass(argument);
                        break;
                    case "STAT":
                        handleStat();
                        break;
                    case "LIST":
                        handleList();
                        break;
                    case "RETR":
                        handleRetr(argument);
                        break;
                    case "DELE":
                        handleDele(argument);
                        break;
                    case "RSET":
                        handleRset();
                        break;
                    case "QUIT":
                        handleQuit();
                        return;
                    default:
                        out.println("-ERR Unknown command");
                        break;
                }
            }
            // Connection dropped without QUIT — release lock if held
            if (authenticated && username != null) {
                mailboxLocks.remove(username);
                gui.log("⚠ Connection dropped without QUIT. Lock released for: " + username);
            }
        } catch (IOException e) {
            gui.log("⚠ Connection error: " + e.getMessage());
        } finally {
            // POP3-04 FIX: Always release the lock on unexpected disconnect
            if (username != null) {
                mailboxLocks.remove(username);
            }
            gui.clientDisconnected(clientAddr);
            try { socket.close(); } catch (IOException e) { /* Ignore */ }
        }
    }

    private void handleUser(String arg) {
        File dir = new File("mailserver/" + arg);
        if (dir.exists() && dir.isDirectory()) {
            username = arg;
            userDir = dir;
            out.println("+OK User accepted");
        } else {
            out.println("-ERR User not found");
        }
    }

    private void handlePass(String arg) {
        if (username == null) {
            out.println("-ERR USER required first");
            return;
        }

        // POP3-04 FIX: Acquire exclusive lock on the maildrop (RFC 1939 §8)
        Boolean alreadyLocked = mailboxLocks.putIfAbsent(username, Boolean.TRUE);
        if (alreadyLocked != null) {
            out.println("-ERR Maildrop already locked by another session");
            username = null;
            return;
        }

        // NOTE: Password check intentionally skipped as per project requirements
        authenticated = true;

        File[] files = userDir.listFiles();
        if (files == null) {
            emails = new ArrayList<>();
        } else {
            emails = new ArrayList<>(Arrays.asList(files));
        }

        deletionFlags = new ArrayList<>();
        for (int i = 0; i < emails.size(); i++) {
            deletionFlags.add(false);
        }
        out.println("+OK Password accepted");
    }

    private void handleStat() {
        if (!authenticated) {
            out.println("-ERR Authentication required");
            return;
        }
        // POP3-02 FIX: Exclude messages marked for deletion (RFC 1939 §5)
        long size = 0;
        int count = 0;
        for (int i = 0; i < emails.size(); i++) {
            if (!deletionFlags.get(i)) {
                count++;
                size += emails.get(i).length();
            }
        }
        out.println("+OK " + count + " " + size);
    }

    private void handleList() {
        if (!authenticated) {
            out.println("-ERR Authentication required");
            return;
        }
        // POP3-02 FIX: Do not list messages marked for deletion (RFC 1939 §5)
        int count = 0;
        for (boolean flag : deletionFlags) if (!flag) count++;
        out.println("+OK " + count + " messages");
        for (int i = 0; i < emails.size(); i++) {
            if (!deletionFlags.get(i)) {
                out.println((i + 1) + " " + emails.get(i).length());
            }
        }
        out.println(".");
    }

    private void handleRetr(String arg) {
        if (!authenticated) {
            out.println("-ERR Authentication required");
            return;
        }
        try {
            int index = Integer.parseInt(arg) - 1;
            if (index < 0 || index >= emails.size()) {
                out.println("-ERR No such message");
                return;
            }
            // POP3-03 FIX: Reject RETR on messages marked for deletion (RFC 1939 §5)
            if (deletionFlags.get(index)) {
                out.println("-ERR Message marked for deletion");
                return;
            }
            File emailFile = emails.get(index);
            out.println("+OK " + emailFile.length() + " octets");
            BufferedReader reader = new BufferedReader(new FileReader(emailFile));
            String line;
            while ((line = reader.readLine()) != null) {
                out.println(line);
            }
            out.println(".");
            reader.close();
        } catch (Exception e) {
            out.println("-ERR Invalid message number");
        }
    }

    private void handleDele(String arg) {
        if (!authenticated) {
            out.println("-ERR Authentication required");
            return;
        }
        try {
            arg = arg.trim();
            int index = Integer.parseInt(arg) - 1;
            if (index < 0 || index >= emails.size()) {
                out.println("-ERR No such message");
                return;
            }
            if (deletionFlags.get(index)) {
                out.println("-ERR Message already marked for deletion");
                return;
            }
            deletionFlags.set(index, true);
            out.println("+OK Message marked for deletion");
        } catch (NumberFormatException nfe) {
            out.println("-ERR Invalid message number");
        } catch (Exception e) {
            out.println("-ERR Invalid message number");
        }
    }

    private void handleRset() {
        if (!authenticated) {
            out.println("-ERR Authentication required");
            return;
        }
        for (int i = 0; i < deletionFlags.size(); i++) {
            deletionFlags.set(i, false);
        }
        out.println("+OK Deletion marks reset");
    }

    private void handleQuit() {
        // Apply deletions on QUIT (RFC 1939 UPDATE state)
        for (int i = deletionFlags.size() - 1; i >= 0; i--) {
            if (deletionFlags.get(i)) {
                File emailFile = emails.get(i);
                if (emailFile.delete()) {
                    gui.log("Deleted email: " + emailFile.getAbsolutePath());
                    emails.remove(i);
                    deletionFlags.remove(i);
                } else {
                    gui.log("⚠ Failed to delete email: " + emailFile.getAbsolutePath());
                }
            }
        }
        // POP3-04 FIX: Release maildrop lock on QUIT (RFC 1939 §8)
        if (username != null) {
            mailboxLocks.remove(username);
        }
        out.println("+OK POP3 server signing off");
    }
}