package org.example;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class ImapServer {
    private static final int PORT = 1430;
    private static ServerSocket serverSocket;
    private static volatile boolean running = false;
    private static ServerGUI gui;

    public static void main(String[] args) {
        gui = new ServerGUI("IMAP Server", PORT);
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
            gui.log("IMAP Server started on port " + PORT);

            while (running) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    String clientAddr = clientSocket.getInetAddress().getHostAddress();
                    gui.log("Connection from " + clientAddr);
                    gui.clientConnected(clientAddr);
                    new ImapSession(clientSocket, gui, clientAddr).start();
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

class ImapSession extends Thread {
    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private ServerGUI gui;
    private String clientAddr;

    private enum ImapState {
        NOT_AUTHENTICATED,
        AUTHENTICATED,
        SELECTED,
        LOGOUT
    }

    private ImapState state;
    private String username;
    private File userDir;
    private String selectedMailbox;
    private List<File> messages;
    private Set<Integer> deletedFlags;   // 0-based indices marked \Deleted
    private Set<Integer> seenFlags;      // 0-based indices marked \Seen

    // Global lock registry to prevent concurrent access to same mailbox
    private static final ConcurrentHashMap<String, Boolean> mailboxLocks = new ConcurrentHashMap<>();

    public ImapSession(Socket socket, ServerGUI gui, String clientAddr) {
        this.socket = socket;
        this.gui = gui;
        this.clientAddr = clientAddr;
        this.state = ImapState.NOT_AUTHENTICATED;
        this.deletedFlags = new HashSet<>();
        this.seenFlags = new HashSet<>();
    }

    @Override
    public void run() {
        try {
            in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);

            // IMAP greeting (untagged)
            out.println("* OK IMAP4rev1 Service Ready");

            String line;
            while ((line = in.readLine()) != null) {
                gui.log("C: " + line);
                line = line.trim();
                if (line.isEmpty()) continue;

                // Parse tag and command
                int firstSpace = line.indexOf(' ');
                if (firstSpace < 0) {
                    out.println("* BAD Missing command tag");
                    continue;
                }

                String tag = line.substring(0, firstSpace);
                String rest = line.substring(firstSpace + 1).trim();

                int secondSpace = rest.indexOf(' ');
                String command;
                String arguments;
                if (secondSpace < 0) {
                    command = rest.toUpperCase();
                    arguments = "";
                } else {
                    command = rest.substring(0, secondSpace).toUpperCase();
                    arguments = rest.substring(secondSpace + 1).trim();
                }

                switch (command) {
                    // --- Any State commands ---
                    case "CAPABILITY":
                        handleCapability(tag);
                        break;
                    case "NOOP":
                        handleNoop(tag);
                        break;
                    case "LOGOUT":
                        handleLogout(tag);
                        return;

                    // --- Not Authenticated state ---
                    case "LOGIN":
                        handleLogin(tag, arguments);
                        break;

                    // --- Authenticated state ---
                    case "SELECT":
                        handleSelect(tag, arguments);
                        break;
                    case "LIST":
                        handleList(tag, arguments);
                        break;
                    case "LSUB":
                        handleLsub(tag, arguments);
                        break;

                    // --- Selected state ---
                    case "FETCH":
                        handleFetch(tag, arguments);
                        break;
                    case "STORE":
                        handleStore(tag, arguments);
                        break;
                    case "SEARCH":
                        handleSearch(tag, arguments);
                        break;
                    case "EXPUNGE":
                        handleExpunge(tag);
                        break;
                    case "CLOSE":
                        handleClose(tag);
                        break;

                    default:
                        out.println(tag + " BAD Unknown command");
                        break;
                }

                if (state == ImapState.LOGOUT) return;
            }
        } catch (IOException e) {
            gui.log("⚠ IMAP connection error: " + e.getMessage());
        } finally {
            if (username != null) {
                mailboxLocks.remove(username);
            }
            gui.clientDisconnected(clientAddr);
            try { socket.close(); } catch (IOException e) { /* ignore */ }
        }
    }

    // ========================== Any State ==========================

    private void handleCapability(String tag) {
        out.println("* CAPABILITY IMAP4rev1 LOGIN");
        out.println(tag + " OK CAPABILITY completed");
    }

    private void handleNoop(String tag) {
        out.println(tag + " OK NOOP completed");
    }

    private void handleLogout(String tag) {
        // Silently expunge deleted messages on logout if in selected state
        if (state == ImapState.SELECTED) {
            performExpunge(false);
        }
        out.println("* BYE IMAP4rev1 Server logging out");
        out.println(tag + " OK LOGOUT completed");
        if (username != null) {
            mailboxLocks.remove(username);
        }
        state = ImapState.LOGOUT;
    }

    // ========================== Not Authenticated ==========================

    private void handleLogin(String tag, String arguments) {
        if (state != ImapState.NOT_AUTHENTICATED) {
            out.println(tag + " BAD Already authenticated");
            return;
        }

        // Parse: LOGIN <username> <password>
        String[] parts = parseLoginArgs(arguments);
        if (parts == null || parts.length < 2) {
            out.println(tag + " BAD Missing arguments for LOGIN");
            return;
        }

        String user = parts[0];
        // Password check skipped as per project requirements (matching POP3 pattern)

        File dir = new File("mailserver/" + user);
        if (!dir.exists() || !dir.isDirectory()) {
            out.println(tag + " NO LOGIN failed: user not found");
            return;
        }

        // Acquire exclusive lock on the mailbox
        Boolean alreadyLocked = mailboxLocks.putIfAbsent(user, Boolean.TRUE);
        if (alreadyLocked != null) {
            out.println(tag + " NO Mailbox is locked by another session");
            return;
        }

        username = user;
        userDir = dir;
        state = ImapState.AUTHENTICATED;
        out.println(tag + " OK LOGIN completed");
    }

    /**
     * Parse LOGIN arguments, handling both quoted and unquoted values.
     * e.g., LOGIN user pass  or  LOGIN "user name" "my pass"
     */
    private String[] parseLoginArgs(String args) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        while (i < args.length() && tokens.size() < 2) {
            // Skip whitespace
            while (i < args.length() && args.charAt(i) == ' ') i++;
            if (i >= args.length()) break;

            if (args.charAt(i) == '"') {
                // Quoted string
                i++; // skip opening quote
                StringBuilder sb = new StringBuilder();
                while (i < args.length() && args.charAt(i) != '"') {
                    if (args.charAt(i) == '\\' && i + 1 < args.length()) {
                        i++; // skip escape
                    }
                    sb.append(args.charAt(i));
                    i++;
                }
                if (i < args.length()) i++; // skip closing quote
                tokens.add(sb.toString());
            } else {
                // Unquoted token
                int start = i;
                while (i < args.length() && args.charAt(i) != ' ') i++;
                tokens.add(args.substring(start, i));
            }
        }
        return tokens.toArray(new String[0]);
    }

    // ========================== Authenticated ==========================

    private void handleSelect(String tag, String arguments) {
        if (state != ImapState.AUTHENTICATED && state != ImapState.SELECTED) {
            out.println(tag + " BAD LOGIN required first");
            return;
        }

        String mailboxName = arguments.replaceAll("\"", "").trim().toUpperCase();
        if (!mailboxName.equals("INBOX")) {
            out.println(tag + " NO Mailbox does not exist");
            return;
        }

        // Load messages from the user's directory
        loadMessages();

        selectedMailbox = "INBOX";
        state = ImapState.SELECTED;

        int messageCount = messages.size();
        int recentCount = 0; // Simplified: no recent tracking

        out.println("* " + messageCount + " EXISTS");
        out.println("* " + recentCount + " RECENT");
        out.println("* OK [UIDVALIDITY 1]");
        out.println("* FLAGS (\\Seen \\Deleted)");
        out.println("* OK [PERMANENTFLAGS (\\Seen \\Deleted)]");
        out.println(tag + " OK [READ-WRITE] SELECT completed");
    }

    private void handleList(String tag, String arguments) {
        if (state != ImapState.AUTHENTICATED && state != ImapState.SELECTED) {
            out.println(tag + " BAD LOGIN required first");
            return;
        }

        // Simplified: only INBOX exists
        out.println("* LIST (\\HasNoChildren) \"/\" \"INBOX\"");
        out.println(tag + " OK LIST completed");
    }

    private void handleLsub(String tag, String arguments) {
        if (state != ImapState.AUTHENTICATED && state != ImapState.SELECTED) {
            out.println(tag + " BAD LOGIN required first");
            return;
        }

        out.println("* LSUB () \"/\" \"INBOX\"");
        out.println(tag + " OK LSUB completed");
    }

    // ========================== Selected ==========================

    private void handleFetch(String tag, String arguments) {
        if (state != ImapState.SELECTED) {
            out.println(tag + " BAD No mailbox selected");
            return;
        }

        // Parse: FETCH <sequence> <data-item>
        // e.g.:  FETCH 1 BODY[]  or  FETCH 1 FLAGS  or  FETCH 1:3 (FLAGS BODY[])
        int space = arguments.indexOf(' ');
        if (space < 0) {
            out.println(tag + " BAD Missing FETCH arguments");
            return;
        }

        String sequenceStr = arguments.substring(0, space);
        String dataItems = arguments.substring(space + 1).trim().toUpperCase();

        List<Integer> indices = parseSequenceSet(sequenceStr);
        if (indices.isEmpty()) {
            out.println(tag + " BAD Invalid message sequence");
            return;
        }

        for (int idx : indices) {
            if (idx < 0 || idx >= messages.size()) continue;

            int msgNum = idx + 1;
            File emailFile = messages.get(idx);

            StringBuilder response = new StringBuilder();
            response.append("* ").append(msgNum).append(" FETCH (");

            boolean first = true;

            if (dataItems.contains("FLAGS")) {
                if (!first) response.append(" ");
                response.append("FLAGS (");
                response.append(buildFlags(idx));
                response.append(")");
                first = false;
            }

            if (dataItems.contains("RFC822.SIZE")) {
                if (!first) response.append(" ");
                response.append("RFC822.SIZE ").append(emailFile.length());
                first = false;
            }

            if (dataItems.contains("BODY[]") || dataItems.contains("BODY[HEADER]")
                    || dataItems.contains("RFC822") || dataItems.contains("BODY.PEEK[]")) {

                boolean headerOnly = dataItems.contains("BODY[HEADER]");
                boolean peek = dataItems.contains("BODY.PEEK[]");

                String content = readFileContent(emailFile, headerOnly);

                if (!first) response.append(" ");

                if (headerOnly) {
                    response.append("BODY[HEADER] {").append(content.length()).append("}\r\n");
                } else {
                    response.append("BODY[] {").append(content.length()).append("}\r\n");
                }
                response.append(content);

                // Mark as \Seen unless it's a PEEK
                if (!peek) {
                    seenFlags.add(idx);
                }

                first = false;
            }

            if (dataItems.contains("INTERNALDATE")) {
                if (!first) response.append(" ");
                long lastModified = emailFile.lastModified();
                Date date = new Date(lastModified);
                java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("dd-MMM-yyyy HH:mm:ss Z", Locale.US);
                response.append("INTERNALDATE \"").append(sdf.format(date)).append("\"");
                first = false;
            }

            if (dataItems.contains("ENVELOPE")) {
                if (!first) response.append(" ");
                response.append(buildEnvelope(emailFile));
                first = false;
            }

            response.append(")");
            out.println(response.toString());
        }

        out.println(tag + " OK FETCH completed");
    }

    private void handleStore(String tag, String arguments) {
        if (state != ImapState.SELECTED) {
            out.println(tag + " BAD No mailbox selected");
            return;
        }

        // Parse: STORE <sequence> +FLAGS (\Deleted) or -FLAGS (\Seen) etc.
        int space = arguments.indexOf(' ');
        if (space < 0) {
            out.println(tag + " BAD Missing STORE arguments");
            return;
        }

        String sequenceStr = arguments.substring(0, space);
        String flagAction = arguments.substring(space + 1).trim();

        List<Integer> indices = parseSequenceSet(sequenceStr);
        if (indices.isEmpty()) {
            out.println(tag + " BAD Invalid message sequence");
            return;
        }

        boolean adding;
        String flagsPart;
        String upperAction = flagAction.toUpperCase();

        if (upperAction.startsWith("+FLAGS")) {
            adding = true;
            flagsPart = flagAction.substring(6).trim();
        } else if (upperAction.startsWith("-FLAGS")) {
            adding = false;
            flagsPart = flagAction.substring(6).trim();
        } else if (upperAction.startsWith("FLAGS")) {
            adding = true; // Replace mode: treat as set
            flagsPart = flagAction.substring(5).trim();
        } else {
            out.println(tag + " BAD Invalid STORE arguments");
            return;
        }

        // Extract flags from parentheses: (\Deleted \Seen)
        flagsPart = flagsPart.replaceAll("[()]", "").trim().toUpperCase();
        Set<String> flags = new HashSet<>(Arrays.asList(flagsPart.split("\\s+")));

        for (int idx : indices) {
            if (idx < 0 || idx >= messages.size()) continue;

            if (flags.contains("\\DELETED")) {
                if (adding) {
                    deletedFlags.add(idx);
                } else {
                    deletedFlags.remove(idx);
                }
            }

            if (flags.contains("\\SEEN")) {
                if (adding) {
                    seenFlags.add(idx);
                } else {
                    seenFlags.remove(idx);
                }
            }

            int msgNum = idx + 1;
            out.println("* " + msgNum + " FETCH (FLAGS (" + buildFlags(idx) + "))");
        }

        out.println(tag + " OK STORE completed");
    }

    private void handleSearch(String tag, String arguments) {
        if (state != ImapState.SELECTED) {
            out.println(tag + " BAD No mailbox selected");
            return;
        }

        String criteria = arguments.toUpperCase();
        List<Integer> results = new ArrayList<>();

        for (int i = 0; i < messages.size(); i++) {
            if (deletedFlags.contains(i)) continue;

            if (criteria.equals("ALL")) {
                results.add(i + 1);
            } else if (criteria.startsWith("FROM ")) {
                String searchTerm = arguments.substring(5).trim().toLowerCase();
                String content = readFileContent(messages.get(i), true);
                if (content.toLowerCase().contains("from: " + searchTerm) ||
                    content.toLowerCase().contains("from:" + searchTerm)) {
                    results.add(i + 1);
                }
            } else if (criteria.startsWith("SUBJECT ")) {
                String searchTerm = arguments.substring(8).trim().toLowerCase();
                String content = readFileContent(messages.get(i), true);
                if (content.toLowerCase().contains("subject: " + searchTerm) ||
                    content.toLowerCase().contains("subject:" + searchTerm)) {
                    results.add(i + 1);
                }
            } else if (criteria.equals("UNSEEN")) {
                if (!seenFlags.contains(i)) {
                    results.add(i + 1);
                }
            } else if (criteria.equals("SEEN")) {
                if (seenFlags.contains(i)) {
                    results.add(i + 1);
                }
            } else if (criteria.equals("DELETED")) {
                if (deletedFlags.contains(i)) {
                    results.add(i + 1);
                }
            } else {
                out.println(tag + " BAD Unsupported search criteria");
                return;
            }
        }

        StringBuilder sb = new StringBuilder("* SEARCH");
        for (int msgNum : results) {
            sb.append(" ").append(msgNum);
        }
        out.println(sb.toString());
        out.println(tag + " OK SEARCH completed");
    }

    private void handleExpunge(String tag) {
        if (state != ImapState.SELECTED) {
            out.println(tag + " BAD No mailbox selected");
            return;
        }
        performExpunge(true);
        out.println(tag + " OK EXPUNGE completed");
    }

    private void handleClose(String tag) {
        if (state != ImapState.SELECTED) {
            out.println(tag + " BAD No mailbox selected");
            return;
        }
        // CLOSE silently expunges, then returns to authenticated state
        performExpunge(false);
        selectedMailbox = null;
        messages = null;
        deletedFlags.clear();
        seenFlags.clear();
        state = ImapState.AUTHENTICATED;
        out.println(tag + " OK CLOSE completed");
    }

    // ========================== Helpers ==========================

    private void loadMessages() {
        deletedFlags.clear();
        seenFlags.clear();
        File[] files = userDir.listFiles();
        if (files == null) {
            messages = new ArrayList<>();
        } else {
            messages = new ArrayList<>(Arrays.asList(files));
            // Sort by filename (timestamp-based naming ensures chronological order)
            messages.sort(Comparator.comparing(File::getName));
        }
    }

    /**
     * Expunge messages marked with \Deleted.
     * @param sendUntagged if true, send untagged EXPUNGE responses for each deleted message
     */
    private void performExpunge(boolean sendUntagged) {
        if (messages == null) return;

        // Process in reverse to maintain correct indices
        List<Integer> toDelete = new ArrayList<>(deletedFlags);
        Collections.sort(toDelete, Collections.reverseOrder());

        for (int idx : toDelete) {
            if (idx >= 0 && idx < messages.size()) {
                File emailFile = messages.get(idx);
                if (emailFile.delete()) {
                    gui.log("IMAP: Deleted email: " + emailFile.getAbsolutePath());
                    if (sendUntagged) {
                        out.println("* " + (idx + 1) + " EXPUNGE");
                    }
                    messages.remove(idx);
                } else {
                    gui.log("⚠ IMAP: Failed to delete email: " + emailFile.getAbsolutePath());
                }
            }
        }
        deletedFlags.clear();

        // Rebuild seen flags with new indices
        Set<Integer> newSeenFlags = new HashSet<>();
        // After deletion, indices shift — for simplicity, clear seen flags
        seenFlags.clear();
    }

    /**
     * Parse an IMAP sequence set (e.g., "1", "1:3", "1,3,5", "1:*").
     * Returns 0-based indices.
     */
    private List<Integer> parseSequenceSet(String seq) {
        List<Integer> result = new ArrayList<>();
        if (messages == null || messages.isEmpty()) return result;

        String[] parts = seq.split(",");
        for (String part : parts) {
            part = part.trim();
            if (part.contains(":")) {
                String[] range = part.split(":");
                int start, end;
                try {
                    start = range[0].equals("*") ? messages.size() : Integer.parseInt(range[0]);
                    end = range[1].equals("*") ? messages.size() : Integer.parseInt(range[1]);
                } catch (NumberFormatException e) {
                    continue;
                }
                if (start > end) { int tmp = start; start = end; end = tmp; }
                for (int i = start; i <= end; i++) {
                    int idx = i - 1; // Convert to 0-based
                    if (idx >= 0 && idx < messages.size()) {
                        result.add(idx);
                    }
                }
            } else {
                try {
                    int num = part.equals("*") ? messages.size() : Integer.parseInt(part);
                    int idx = num - 1;
                    if (idx >= 0 && idx < messages.size()) {
                        result.add(idx);
                    }
                } catch (NumberFormatException e) {
                    // skip invalid
                }
            }
        }
        return result;
    }

    private String buildFlags(int idx) {
        StringBuilder sb = new StringBuilder();
        if (seenFlags.contains(idx)) {
            sb.append("\\Seen");
        }
        if (deletedFlags.contains(idx)) {
            if (sb.length() > 0) sb.append(" ");
            sb.append("\\Deleted");
        }
        return sb.toString();
    }

    /**
     * Read file content. If headerOnly is true, read up to the first blank line.
     */
    private String readFileContent(File file, boolean headerOnly) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (headerOnly && line.trim().isEmpty()) {
                    sb.append("\r\n");
                    break;
                }
                sb.append(line).append("\r\n");
            }
        } catch (IOException e) {
            gui.log("⚠ Error reading email file: " + e.getMessage());
        }
        return sb.toString();
    }

    /**
     * Build a simplified ENVELOPE response from the email headers.
     */
    private String buildEnvelope(File file) {
        String from = "NIL", to = "NIL", subject = "NIL", date = "NIL";
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.trim().isEmpty()) break; // End of headers
                if (line.toLowerCase().startsWith("from:")) {
                    from = "\"" + line.substring(5).trim() + "\"";
                } else if (line.toLowerCase().startsWith("to:")) {
                    to = "\"" + line.substring(3).trim() + "\"";
                } else if (line.toLowerCase().startsWith("subject:")) {
                    subject = "\"" + line.substring(8).trim() + "\"";
                } else if (line.toLowerCase().startsWith("date:")) {
                    date = "\"" + line.substring(5).trim() + "\"";
                }
            }
        } catch (IOException e) {
            gui.log("⚠ Error reading envelope: " + e.getMessage());
        }
        return "ENVELOPE (" + date + " " + subject + " " + from + " " + to + ")";
    }
}
