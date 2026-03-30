package org.example;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reusable Swing GUI for monitoring and controlling a mail server.
 * Displays server name, port, active client count, connection log,
 * and a Start/Stop button to control the server.
 */
public class ServerGUI extends JFrame {
    private final String serverName;
    private final int port;
    private final AtomicInteger clientCount = new AtomicInteger(0);

    private JLabel clientCountLabel;
    private JTextArea logArea;
    private JLabel statusDot;
    private JLabel statusText;
    private JButton toggleButton;
    private boolean serverRunning = false;

    /** Callback interface for start/stop actions */
    public interface ServerController {
        void onStart();
        void onStop();
    }

    private ServerController controller;

    // Color scheme (dark theme)
    private static final Color BG_PRIMARY = new Color(15, 15, 23);
    private static final Color BG_SECONDARY = new Color(22, 22, 31);
    private static final Color BG_TERTIARY = new Color(30, 30, 46);
    private static final Color TEXT_PRIMARY = new Color(232, 232, 240);
    private static final Color TEXT_SECONDARY = new Color(152, 152, 176);
    private static final Color TEXT_MUTED = new Color(96, 96, 120);
    private static final Color ACCENT = new Color(99, 102, 241);
    private static final Color GREEN = new Color(34, 197, 94);
    private static final Color RED = new Color(239, 68, 68);
    private static final Color BORDER = new Color(255, 255, 255, 15);

    public ServerGUI(String serverName, int port) {
        this.serverName = serverName;
        this.port = port;
        SwingUtilities.invokeLater(this::buildUI);
    }

    /** Set the controller that will receive start/stop commands */
    public void setController(ServerController controller) {
        this.controller = controller;
    }

    private void buildUI() {
        setTitle(serverName + " — Port " + port);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(480, 560);
        setMinimumSize(new Dimension(380, 440));
        getContentPane().setBackground(BG_PRIMARY);

        // Position windows side by side
        int xOffset = 0;
        if (serverName.contains("SMTP")) xOffset = 0;
        else if (serverName.contains("POP3")) xOffset = 500;
        else if (serverName.contains("IMAP")) xOffset = 1000;
        setLocation(xOffset, 100);

        setLayout(new BorderLayout(0, 0));

        // ===== Header Panel =====
        JPanel headerPanel = new JPanel();
        headerPanel.setLayout(new BoxLayout(headerPanel, BoxLayout.Y_AXIS));
        headerPanel.setBackground(BG_SECONDARY);
        headerPanel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER),
            BorderFactory.createEmptyBorder(20, 24, 16, 24)
        ));

        // Server name + status row
        JPanel nameRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        nameRow.setOpaque(false);

        statusDot = new JLabel("\u25CF");
        statusDot.setForeground(TEXT_MUTED);
        statusDot.setFont(new Font("SansSerif", Font.PLAIN, 14));

        JLabel nameLabel = new JLabel(serverName);
        nameLabel.setForeground(TEXT_PRIMARY);
        nameLabel.setFont(new Font("SansSerif", Font.BOLD, 20));

        JLabel portLabel = new JLabel("  Port " + port);
        portLabel.setForeground(TEXT_MUTED);
        portLabel.setFont(new Font("Monospaced", Font.PLAIN, 13));

        statusText = new JLabel("  Arrêté");
        statusText.setForeground(RED);
        statusText.setFont(new Font("SansSerif", Font.BOLD, 12));

        nameRow.add(statusDot);
        nameRow.add(nameLabel);
        nameRow.add(portLabel);
        nameRow.add(statusText);
        nameRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        // Client count row
        JPanel countPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 4));
        countPanel.setOpaque(false);

        clientCountLabel = new JLabel("0");
        clientCountLabel.setForeground(ACCENT);
        clientCountLabel.setFont(new Font("SansSerif", Font.BOLD, 36));

        JLabel countText = new JLabel("  clients connectés");
        countText.setForeground(TEXT_SECONDARY);
        countText.setFont(new Font("SansSerif", Font.PLAIN, 14));

        countPanel.add(clientCountLabel);
        countPanel.add(countText);
        countPanel.setAlignmentX(Component.LEFT_ALIGNMENT);

        // Start/Stop button row
        JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 4));
        buttonRow.setOpaque(false);
        buttonRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        toggleButton = new JButton("▶  Démarrer");
        toggleButton.setFont(new Font("SansSerif", Font.BOLD, 13));
        toggleButton.setForeground(Color.WHITE);
        toggleButton.setBackground(GREEN);
        toggleButton.setFocusPainted(false);
        toggleButton.setBorderPainted(false);
        toggleButton.setCursor(new Cursor(Cursor.HAND_CURSOR));
        toggleButton.setPreferredSize(new Dimension(160, 36));
        toggleButton.addActionListener(e -> onToggle());

        buttonRow.add(toggleButton);

        headerPanel.add(nameRow);
        headerPanel.add(countPanel);
        headerPanel.add(buttonRow);

        add(headerPanel, BorderLayout.NORTH);

        // ===== Log Panel =====
        JPanel logPanel = new JPanel(new BorderLayout());
        logPanel.setBackground(BG_PRIMARY);
        logPanel.setBorder(BorderFactory.createEmptyBorder(12, 16, 16, 16));

        JLabel logTitle = new JLabel("Journal des connexions");
        logTitle.setForeground(TEXT_MUTED);
        logTitle.setFont(new Font("SansSerif", Font.BOLD, 11));
        logTitle.setBorder(BorderFactory.createEmptyBorder(0, 4, 8, 0));

        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setBackground(BG_TERTIARY);
        logArea.setForeground(TEXT_SECONDARY);
        logArea.setCaretColor(ACCENT);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        logArea.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JScrollPane scrollPane = new JScrollPane(logArea);
        scrollPane.setBorder(BorderFactory.createLineBorder(BORDER, 1));
        scrollPane.getViewport().setBackground(BG_TERTIARY);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);

        logPanel.add(logTitle, BorderLayout.NORTH);
        logPanel.add(scrollPane, BorderLayout.CENTER);

        add(logPanel, BorderLayout.CENTER);

        // Initial log
        log("Interface prête. Cliquez sur Démarrer pour lancer le serveur.");

        setVisible(true);
    }

    /** Handle the Start/Stop toggle button click */
    private void onToggle() {
        if (controller == null) return;

        if (!serverRunning) {
            // Start the server
            toggleButton.setEnabled(false);
            toggleButton.setText("Démarrage...");
            new Thread(() -> {
                controller.onStart();
            }).start();
        } else {
            // Stop the server
            toggleButton.setEnabled(false);
            toggleButton.setText("Arrêt...");
            new Thread(() -> {
                controller.onStop();
            }).start();
        }
    }

    /** Called by the server once it has started listening */
    public void setServerRunning(boolean running) {
        this.serverRunning = running;
        SwingUtilities.invokeLater(() -> {
            if (running) {
                statusDot.setForeground(GREEN);
                statusText.setText("  En marche");
                statusText.setForeground(GREEN);
                toggleButton.setText("■  Arrêter");
                toggleButton.setBackground(RED);
                toggleButton.setEnabled(true);
                log("Serveur démarré sur le port " + port);
            } else {
                statusDot.setForeground(TEXT_MUTED);
                statusText.setText("  Arrêté");
                statusText.setForeground(RED);
                toggleButton.setText("▶  Démarrer");
                toggleButton.setBackground(GREEN);
                toggleButton.setEnabled(true);
                clientCount.set(0);
                clientCountLabel.setText("0");
                log("Serveur arrêté");
            }
        });
    }

    /** Called when a new client connects. Thread-safe. */
    public void clientConnected(String clientAddress) {
        int count = clientCount.incrementAndGet();
        SwingUtilities.invokeLater(() -> {
            clientCountLabel.setText(String.valueOf(count));
            log("+ Connecté : " + clientAddress);
        });
    }

    /** Called when a client disconnects. Thread-safe. */
    public void clientDisconnected(String clientAddress) {
        int count = clientCount.decrementAndGet();
        if (count < 0) count = 0;
        final int c = count;
        clientCount.set(c);
        SwingUtilities.invokeLater(() -> {
            clientCountLabel.setText(String.valueOf(c));
            log("- Déconnecté : " + clientAddress);
        });
    }

    /** Add a timestamped message to the log. Thread-safe. */
    public void log(String message) {
        String timestamp = new SimpleDateFormat("HH:mm:ss").format(new Date());
        String entry = "[" + timestamp + "] " + message + "\n";
        SwingUtilities.invokeLater(() -> {
            logArea.append(entry);
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }
}
