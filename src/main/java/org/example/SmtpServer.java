package org.example;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class SmtpServer {
    private static final int PORT = 2525;
    private static ServerSocket serverSocket;
    private static volatile boolean running = false;
    private static ServerGUI gui;

    public static void main(String[] args) {
        gui = new ServerGUI("SMTP Server", PORT);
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
            gui.log("SMTP Server started on port " + PORT);

            while (running) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    String clientAddr = clientSocket.getInetAddress().getHostAddress();
                    gui.log("Connection from " + clientAddr);
                    gui.clientConnected(clientAddr);
                    new SmtpSession(clientSocket, gui, clientAddr).start();
                } catch (SocketException e) {
                    if (!running) break; // Server was stopped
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

class SmtpSession extends Thread {
    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private ServerGUI gui;
    private String clientAddr;

    private enum SmtpState {
        CONNECTED,
        HELO_RECEIVED,
        MAIL_FROM_SET,
        RCPT_TO_SET,
        DATA_RECEIVING
    }

    private SmtpState state;
    private String sender;
    private List<String> recipients;
    private StringBuilder dataBuffer;

    public SmtpSession(Socket socket, ServerGUI gui, String clientAddr) {
        this.socket = socket;
        this.gui = gui;
        this.clientAddr = clientAddr;
        this.state = SmtpState.CONNECTED;
        this.recipients = new ArrayList<>();
        this.dataBuffer = new StringBuilder();
    }

    @Override
    public void run() {
        try {
            // SMTP-03 FIX: Add read timeout (5 minutes per RFC 5321 §4.5.3.2)
            socket.setSoTimeout(300_000);

            in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);

            out.println("220 localhost SMTP Server Ready");

            String line;
            while ((line = in.readLine()) != null) {
                gui.log("C: " + line);
                // SMTP-04 FIX: Normalize command to uppercase for case-insensitive matching (RFC 5321 §2.4)
                String upperLine = line.toUpperCase();

                if (state == SmtpState.DATA_RECEIVING) {
                    if (line.equals(".")) {
                        saveEmail();
                        gui.log("Message livré avec succès");
                        out.println("250 OK Message delivered");
                        state = SmtpState.HELO_RECEIVED;
                        sender = null;
                        recipients.clear();
                        dataBuffer = new StringBuilder();
                    } else {
                        // SMTP-08 FIX: Handle dot-stuffing (RFC 5321 §4.5.2)
                        if (line.startsWith("..")) {
                            line = line.substring(1);
                        }
                        dataBuffer.append(line).append("\r\n");
                    }
                    continue;
                }

                if (upperLine.startsWith("HELO") || upperLine.startsWith("EHLO")) {
                    state = SmtpState.HELO_RECEIVED;
                    sender = null;
                    recipients.clear();
                    out.println("250 Hello " + line.substring(4).trim());
                } else if (upperLine.startsWith("MAIL FROM:")) {
                    if (state == SmtpState.CONNECTED) {
                        out.println("503 Bad sequence of commands - send HELO first");
                        continue;
                    }
                    sender = extractAddress(line.substring(10));
                    recipients.clear();
                    state = SmtpState.MAIL_FROM_SET;
                    out.println("250 OK Sender: " + sender);
                } else if (upperLine.startsWith("RCPT TO:")) {
                    if (state != SmtpState.MAIL_FROM_SET && state != SmtpState.RCPT_TO_SET) {
                        out.println("503 Bad sequence of commands");
                        continue;
                    }
                    String recipient = extractAddress(line.substring(8));
                    recipients.add(recipient);
                    state = SmtpState.RCPT_TO_SET;
                    out.println("250 OK Recipient: " + recipient);
                } else if (upperLine.equals("DATA")) {
                    if (state != SmtpState.RCPT_TO_SET) {
                        out.println("503 Bad sequence of commands");
                        continue;
                    }
                    state = SmtpState.DATA_RECEIVING;
                    dataBuffer = new StringBuilder();
                    out.println("354 Start input; end with <CRLF>.<CRLF>");
                } else if (upperLine.equals("RSET")) {
                    state = SmtpState.HELO_RECEIVED;
                    sender = null;
                    recipients.clear();
                    dataBuffer = new StringBuilder();
                    out.println("250 OK Reset");
                } else if (upperLine.equals("NOOP")) {
                    out.println("250 OK");
                } else if (upperLine.equals("QUIT")) {
                    gui.log("Client a envoyé QUIT");
                    out.println("221 Bye");
                    break;
                } else {
                    out.println("500 Command unrecognized");
                }
            }
        } catch (SocketTimeoutException e) {
            gui.log("⚠ Session timed out: " + e.getMessage());
            out.println("421 Timeout: closing transmission channel");
        } catch (IOException e) {
            e.printStackTrace();
        } finally {
            gui.clientDisconnected(clientAddr);
            try { socket.close(); } catch (IOException e) { /* ignore */ }
        }
    }

    private String extractAddress(String input) {
        input = input.trim();
        if (input.startsWith("<") && input.endsWith(">")) {
            return input.substring(1, input.length() - 1);
        }
        return input;
    }

    private void saveEmail() {
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
        String emailContent = "From: " + sender + "\r\n";
        for (String recipient : recipients) {
            emailContent += "To: " + recipient + "\r\n";
        }
        String[] dataLines = dataBuffer.toString().split("\r\n");
        String subject = "(No Subject)";
        StringBuilder body = new StringBuilder();
        boolean inHeaders = true;
        boolean hasSubjectHeader = false;
        for (String dataLine : dataLines) {
            if (inHeaders) {
                if (dataLine.toLowerCase().startsWith("subject:")) {
                    subject = dataLine.substring(8).trim();
                    hasSubjectHeader = true;
                } else if (dataLine.isEmpty()) {
                    inHeaders = false;
                }
            } else {
                if (body.length() > 0) body.append("\r\n");
                body.append(dataLine);
            }
        }
        if (!hasSubjectHeader && body.length() == 0) {
            body.append(dataBuffer.toString().trim());
        }
        emailContent += "Subject: " + subject + "\r\n";
        emailContent += "Date: " + new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(new Date()) + "\r\n";
        emailContent += "\r\n";
        emailContent += body.toString();

        for (String recipient : recipients) {
            String username = recipient.contains("@") ? recipient.split("@")[0] : recipient;
            File userDir = new File("mailserver/" + username);
            if (!userDir.exists()) {
                userDir.mkdirs();
                gui.log("Created new mailbox for user: " + username);
            }
            File emailFile = new File(userDir, timestamp + ".txt");
            try (PrintWriter writer = new PrintWriter(new FileWriter(emailFile))) {
                writer.print(emailContent);
                gui.log("Email saved: " + emailFile.getAbsolutePath());
                gui.log("Email reçu pour " + username + " de " + sender);
            } catch (IOException e) {
                gui.log("⚠ Failed to save email: " + e.getMessage());
            }
        }
    }
}