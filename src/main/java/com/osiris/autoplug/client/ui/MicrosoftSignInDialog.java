package com.osiris.autoplug.client.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Beginner-friendly, automated Microsoft sign-in assistant:
 * automatically copies the device code to the clipboard, opens Microsoft's verification page,
 * shows large plain-language 1-2-3 steps, translates cryptic Xbox/Minecraft auth errors into
 * actionable recovery steps, and closes automatically once sign-in completes.
 */
final class MicrosoftSignInDialog extends JDialog {
    static final String DEFAULT_LOGIN_URL = "https://www.microsoft.com/link";
    static final String LOOPBACK_PREFIX = "LOOPBACK_URL:";
    private static final Pattern URL_PATTERN = Pattern.compile("https://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE_AFTER_WORD = Pattern.compile("(?:enter(?:\\s+the)?\\s+code|code)\\s+([A-Z0-9]{4,12}(?:-[A-Z0-9]{2,8})?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern STANDALONE_CODE = Pattern.compile("\\b([A-Z0-9]{4}-[A-Z0-9]{4}|[A-Z0-9]{8,9})\\b");

    @FunctionalInterface
    interface SignInRunner {
        void run(String clientId, boolean remember, Consumer<String> onInstruction) throws Exception;
    }

    @FunctionalInterface
    interface ModeAwareSignInRunner {
        void run(String clientId, boolean remember, boolean useDeviceCode, Consumer<String> onInstruction) throws Exception;
    }

    static final class DevicePrompt {
        final String verificationUrl;
        final String userCode;
        final String rawMessage;

        DevicePrompt(String verificationUrl, String userCode, String rawMessage) {
            this.verificationUrl = verificationUrl;
            this.userCode = userCode;
            this.rawMessage = rawMessage;
        }
    }

    static final class FriendlyError {
        final String title;
        final String explanation;
        final String helpLabel;
        final String helpUrl;
        final boolean needsClientId;

        FriendlyError(String title, String explanation, String helpLabel, String helpUrl, boolean needsClientId) {
            this.title = title;
            this.explanation = explanation;
            this.helpLabel = helpLabel;
            this.helpUrl = helpUrl;
            this.needsClientId = needsClientId;
        }
    }

    private final ModeAwareSignInRunner runner;
    private final Consumer<String> browserOpener;
    private final boolean supportsDeviceFallback;
    private final CardLayout bodyCards = new CardLayout();
    private final JPanel bodyHost = DashboardTheme.transparent(bodyCards);

    // Setup card (only shown when no Microsoft App Client ID is configured yet)
    private final JTextField clientIdField = new JTextField(26);
    private final JLabel setupNote = new JLabel();

    // Active 1-click Loopback browser card (primary!)
    private final JButton loopbackOpenBtn = new JButton("Open Microsoft sign-in in browser", DashboardTheme.icon("link", 13));
    private final JButton switchToDeviceBtn = new JButton("Use one-time code instead");
    private final JProgressBar loopbackBar = new JProgressBar();
    private final JLabel loopbackStatus = new JLabel("Starting local sign-in listener…");

    // Active guided 1-2-3 device-code card (fallback)
    private final JTextField codeField = new JTextField();
    private final JButton copyCodeBtn = new JButton("Copy code", DashboardTheme.icon("copy", 13));
    private final JButton openBrowserBtn = new JButton("Open Microsoft login page", DashboardTheme.icon("link", 13));
    private final JLabel clipboardHint = new JLabel("Preparing your one-time sign-in code…");
    private final JProgressBar waitingBar = new JProgressBar();
    private final JLabel statusLabel = new JLabel("Connecting to Microsoft…");

    // Friendly error card
    private final JLabel errorTitle = new JLabel();
    private final JTextArea errorBody = new JTextArea(3, 36);
    private final JButton errorHelpBtn = new JButton();
    private final JButton errorFallbackBtn = new JButton("Use one-time code");
    private final JButton retryBtn = new JButton("Try again", DashboardTheme.icon("refresh", 13));

    // Shared footer
    private final JCheckBox rememberBox = new JCheckBox("Keep me signed in on this PC", true);
    private final JButton cancelBtn = new JButton("Cancel");

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "autoplug-ms-signin");
        t.setDaemon(true);
        return t;
    });
    private volatile Future<?> activeTask;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile boolean succeeded;
    private volatile String activeUrl = DEFAULT_LOGIN_URL;
    private volatile String activeCode = "";
    private volatile String activeHelpUrl = "";
    private volatile boolean forceDeviceCode;
    private boolean autoOpenedForAttempt;

    MicrosoftSignInDialog(Window owner, String actionDescription, String initialClientId, boolean initialRemember,
                          SignInRunner runner, Consumer<String> browserOpener) {
        this(owner, actionDescription, initialClientId, initialRemember,
                (cid, rem, useDevice, onInstr) -> runner.run(cid, rem, onInstr), browserOpener, false);
    }

    MicrosoftSignInDialog(Window owner, String actionDescription, String initialClientId, boolean initialRemember,
                          ModeAwareSignInRunner runner, Consumer<String> browserOpener) {
        this(owner, actionDescription, initialClientId, initialRemember, runner, browserOpener, true);
    }

    private MicrosoftSignInDialog(Window owner, String actionDescription, String initialClientId, boolean initialRemember,
                                  ModeAwareSignInRunner runner, Consumer<String> browserOpener, boolean supportsDeviceFallback) {
        super(owner, "Sign in to Minecraft", ModalityType.APPLICATION_MODAL);
        this.runner = runner;
        this.browserOpener = browserOpener != null ? browserOpener : MicrosoftSignInDialog::openUrlSafely;
        this.supportsDeviceFallback = supportsDeviceFallback;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setResizable(false);
        rememberBox.setSelected(initialRemember);
        rememberBox.setName("ms-remember");

        String resolvedCid = initialClientId != null ? initialClientId.trim() : "";
        if (resolvedCid.isEmpty()) {
            String envCid = System.getenv("AUTOPLUG_MS_CLIENT_ID");
            if (envCid != null && !envCid.trim().isEmpty()) resolvedCid = envCid.trim();
        }
        clientIdField.setText(resolvedCid);

        JPanel root = DashboardTheme.surface(new BorderLayout(0, 12), 16);
        root.setPreferredSize(new Dimension(470, 340));

        // Header
        JPanel header = DashboardTheme.transparent(new BorderLayout(0, 3));
        JLabel title = new JLabel("Sign in with Microsoft", DashboardTheme.icon("profile", 16), SwingConstants.LEFT);
        title.putClientProperty("html.disable", Boolean.TRUE);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        title.setForeground(DashboardTheme.textPrimary());
        String why = (actionDescription == null || actionDescription.trim().isEmpty())
                ? "Sign in once with your Microsoft account so you can join servers and play worlds."
                : "Sign in once with your Microsoft account to " + actionDescription + ".";
        JLabel subtitle = new JLabel(why);
        subtitle.putClientProperty("html.disable", Boolean.TRUE);
        subtitle.setFont(subtitle.getFont().deriveFont(11.5f));
        DashboardTheme.tint(subtitle, false);
        header.add(title, BorderLayout.NORTH);
        header.add(subtitle, BorderLayout.SOUTH);
        root.add(header, BorderLayout.NORTH);

        bodyHost.add(buildLoopbackCard(), "loopback");
        bodyHost.add(buildGuidedCard(), "guided");
        bodyHost.add(buildSetupCard(), "setup");
        bodyHost.add(buildErrorCard(), "error");
        root.add(bodyHost, BorderLayout.CENTER);

        // Footer
        JPanel footer = DashboardTheme.transparent(new BorderLayout(8, 0));
        rememberBox.setOpaque(false);
        rememberBox.setFont(rememberBox.getFont().deriveFont(11.5f));
        footer.add(rememberBox, BorderLayout.WEST);

        cancelBtn.setName("ms-cancel");
        DashboardTheme.compact(cancelBtn);
        cancelBtn.addActionListener(e -> cancelAndClose());
        footer.add(cancelBtn, BorderLayout.EAST);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        pack();
        setLocationRelativeTo(owner);

        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) {
                if (clientIdField.getText().trim().isEmpty()) {
                    bodyCards.show(bodyHost, "setup");
                    clientIdField.requestFocusInWindow();
                } else {
                    startSignInAttempt();
                }
            }
            @Override public void windowClosing(WindowEvent e) {
                cancelAndClose();
            }
        });
    }

    private JPanel buildLoopbackCard() {
        JPanel card = DashboardTheme.transparent(DashboardTheme.verticalStack());

        JLabel headline = stepLabel("1-Click Browser Sign-In — no code to copy or paste");
        card.add(headline);
        card.add(Box.createVerticalStrut(6));

        JTextArea note = new JTextArea(2, 36);
        note.setEditable(false);
        note.setOpaque(false);
        note.setLineWrap(true);
        note.setWrapStyleWord(true);
        note.setFocusable(false);
        note.setFont(note.getFont().deriveFont(11.5f));
        note.setText("Your browser will open Microsoft's sign-in page directly. Choose your account and approve — AutoPlug finishes signing you in automatically.");
        DashboardTheme.tint(note, false);
        card.add(note);
        card.add(Box.createVerticalStrut(12));

        JPanel btnRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 6, 0));
        loopbackOpenBtn.setName("ms-loopback-open");
        DashboardTheme.compact(loopbackOpenBtn);
        DashboardTheme.primary(loopbackOpenBtn);
        loopbackOpenBtn.addActionListener(e -> browserOpener.accept(activeUrl));
        btnRow.add(loopbackOpenBtn);

        switchToDeviceBtn.setName("ms-switch-device");
        DashboardTheme.compact(switchToDeviceBtn);
        switchToDeviceBtn.setVisible(supportsDeviceFallback);
        switchToDeviceBtn.setToolTipText("Sign in with a one-time code instead (useful if signing in on another device)");
        switchToDeviceBtn.addActionListener(e -> {
            forceDeviceCode = true;
            startSignInAttempt();
        });
        btnRow.add(switchToDeviceBtn);
        card.add(btnRow);
        card.add(Box.createVerticalStrut(14));

        loopbackBar.setName("ms-loopback-bar");
        loopbackBar.setIndeterminate(true);
        loopbackBar.setPreferredSize(new Dimension(240, 6));
        card.add(loopbackBar);
        card.add(Box.createVerticalStrut(6));

        loopbackStatus.setName("ms-loopback-status");
        loopbackStatus.putClientProperty("html.disable", Boolean.TRUE);
        loopbackStatus.setFont(loopbackStatus.getFont().deriveFont(11f));
        DashboardTheme.tint(loopbackStatus, false);
        card.add(loopbackStatus);
        return card;
    }

    private JPanel buildGuidedCard() {
        JPanel card = DashboardTheme.transparent(DashboardTheme.verticalStack());

        // Step 1
        JLabel s1 = stepLabel("1. Open Microsoft's sign-in page in your browser");
        card.add(s1);
        card.add(Box.createVerticalStrut(4));
        openBrowserBtn.setName("ms-open-browser");
        DashboardTheme.compact(openBrowserBtn);
        DashboardTheme.primary(openBrowserBtn);
        openBrowserBtn.addActionListener(e -> browserOpener.accept(activeUrl));
        JPanel s1Row = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        s1Row.add(openBrowserBtn);
        card.add(s1Row);
        card.add(Box.createVerticalStrut(10));

        // Step 2
        JLabel s2 = stepLabel("2. Paste this code there (copied automatically — just press Ctrl+V)");
        card.add(s2);
        card.add(Box.createVerticalStrut(4));

        JPanel codeRow = DashboardTheme.transparent(new BorderLayout(8, 0));
        codeField.setName("ms-user-code");
        codeField.setEditable(false);
        codeField.setHorizontalAlignment(SwingConstants.CENTER);
        codeField.setFont(new Font(Font.MONOSPACED, Font.BOLD, 20));
        codeField.setText("····-····");
        codeField.setBackground(DashboardTheme.subtleSurfaceColor());
        codeField.setForeground(DashboardTheme.textPrimary());
        codeField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true),
                new EmptyBorder(6, 10, 6, 10)));
        codeRow.add(codeField, BorderLayout.CENTER);

        copyCodeBtn.setName("ms-copy-code");
        DashboardTheme.compact(copyCodeBtn);
        copyCodeBtn.addActionListener(e -> {
            if (!activeCode.isEmpty()) {
                copyToClipboard(activeCode);
                copyCodeBtn.setText("Copied ✓");
                clipboardHint.setText("Code copied — press Ctrl+V on Microsoft's page.");
            }
        });
        codeRow.add(copyCodeBtn, BorderLayout.EAST);
        card.add(codeRow);
        card.add(Box.createVerticalStrut(3));

        clipboardHint.setName("ms-clipboard-hint");
        clipboardHint.putClientProperty("html.disable", Boolean.TRUE);
        clipboardHint.setFont(clipboardHint.getFont().deriveFont(10.5f));
        DashboardTheme.tint(clipboardHint, true);
        card.add(clipboardHint);
        card.add(Box.createVerticalStrut(10));

        // Step 3
        JLabel s3 = stepLabel("3. Finish signing in — this window closes and starts your game automatically");
        card.add(s3);
        card.add(Box.createVerticalStrut(6));

        waitingBar.setName("ms-waiting-bar");
        waitingBar.setIndeterminate(true);
        waitingBar.setPreferredSize(new Dimension(240, 6));
        card.add(waitingBar);
        card.add(Box.createVerticalStrut(4));

        statusLabel.setName("ms-status");
        statusLabel.putClientProperty("html.disable", Boolean.TRUE);
        statusLabel.setFont(statusLabel.getFont().deriveFont(11f));
        DashboardTheme.tint(statusLabel, false);
        card.add(statusLabel);

        return card;
    }

    private JPanel buildSetupCard() {
        JPanel card = DashboardTheme.transparent(DashboardTheme.verticalStack());
        JTextArea info = new JTextArea(3, 36);
        info.setEditable(false);
        info.setOpaque(false);
        info.setLineWrap(true);
        info.setWrapStyleWord(true);
        info.setFocusable(false);
        info.setFont(info.getFont().deriveFont(11.5f));
        info.setText("This build has no embedded Microsoft App Client ID yet. Enter your registered public Entra App Client ID once "
                + "(no password is ever entered in AutoPlug) — after that, sign-in runs automatically and stays remembered.");
        DashboardTheme.tint(info, false);
        card.add(info);
        card.add(Box.createVerticalStrut(8));

        JLabel cidLbl = stepLabel("Microsoft App Client ID");
        card.add(cidLbl);
        card.add(Box.createVerticalStrut(4));
        clientIdField.setName("ms-client-id");
        DashboardTheme.compact(clientIdField);
        clientIdField.putClientProperty("JTextField.placeholderText", "e.g. 00000000-0000-0000-0000-000000000000");
        clientIdField.addActionListener(e -> submitSetupClientId());
        card.add(clientIdField);
        card.add(Box.createVerticalStrut(8));

        JPanel btnRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton startBtn = new JButton("Continue to Microsoft", DashboardTheme.icon("login", 13));
        startBtn.setName("ms-start-setup");
        DashboardTheme.compact(startBtn);
        DashboardTheme.primary(startBtn);
        startBtn.addActionListener(e -> submitSetupClientId());
        btnRow.add(startBtn);

        JButton helpLink = new JButton("How to get a Client ID (Guide)", DashboardTheme.icon("link", 12));
        helpLink.setName("ms-client-id-guide");
        DashboardTheme.compact(helpLink);
        helpLink.setToolTipText("Opens Microsoft's public App Registration guide (no login required to read)");
        helpLink.addActionListener(e -> browserOpener.accept("https://learn.microsoft.com/en-us/entra/identity-platform/quickstart-register-app"));
        btnRow.add(helpLink);
        card.add(btnRow);
        card.add(Box.createVerticalStrut(6));

        setupNote.putClientProperty("html.disable", Boolean.TRUE);
        setupNote.setFont(setupNote.getFont().deriveFont(11f));
        setupNote.setForeground(DashboardTheme.errorColor());
        card.add(setupNote);
        return card;
    }

    private JPanel buildErrorCard() {
        JPanel card = DashboardTheme.transparent(DashboardTheme.verticalStack());
        errorTitle.setName("ms-error-title");
        errorTitle.putClientProperty("html.disable", Boolean.TRUE);
        errorTitle.setFont(errorTitle.getFont().deriveFont(Font.BOLD, 13.5f));
        errorTitle.setForeground(DashboardTheme.errorColor());
        card.add(errorTitle);
        card.add(Box.createVerticalStrut(6));

        errorBody.setName("ms-error-body");
        errorBody.setEditable(false);
        errorBody.setOpaque(false);
        errorBody.setLineWrap(true);
        errorBody.setWrapStyleWord(true);
        errorBody.setFocusable(false);
        errorBody.setFont(errorBody.getFont().deriveFont(12f));
        errorBody.setForeground(DashboardTheme.textPrimary());
        card.add(errorBody);
        card.add(Box.createVerticalStrut(12));

        JPanel btnRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 6, 0));
        retryBtn.setName("ms-retry");
        DashboardTheme.compact(retryBtn);
        DashboardTheme.primary(retryBtn);
        retryBtn.addActionListener(e -> startSignInAttempt());
        btnRow.add(retryBtn);

        errorHelpBtn.setName("ms-error-help");
        DashboardTheme.compact(errorHelpBtn);
        errorHelpBtn.setVisible(false);
        errorHelpBtn.addActionListener(e -> {
            if (!activeHelpUrl.isEmpty()) browserOpener.accept(activeHelpUrl);
        });
        btnRow.add(errorHelpBtn);

        errorFallbackBtn.setName("ms-error-device-fallback");
        DashboardTheme.compact(errorFallbackBtn);
        errorFallbackBtn.setVisible(false);
        errorFallbackBtn.addActionListener(e -> {
            forceDeviceCode = true;
            startSignInAttempt();
        });
        btnRow.add(errorFallbackBtn);
        card.add(btnRow);
        return card;
    }

    private void submitSetupClientId() {
        String cid = clientIdField.getText().trim();
        if (!cid.matches("[A-Za-z0-9-]{8,128}")) {
            setupNote.setText("Please enter a valid Microsoft App Client ID (letters, numbers, and dashes).");
            return;
        }
        setupNote.setText("");
        startSignInAttempt();
    }

    private void startSignInAttempt() {
        Future<?> prev = activeTask;
        if (prev != null) prev.cancel(true);
        autoOpenedForAttempt = false;
        activeCode = "";
        activeUrl = DEFAULT_LOGIN_URL;
        codeField.setText("····-····");
        copyCodeBtn.setText("Copy code");
        copyCodeBtn.setEnabled(false);
        clipboardHint.setText("Requesting your one-time sign-in code from Microsoft…");
        statusLabel.setText("Waiting for Microsoft…");
        waitingBar.setIndeterminate(true);
        loopbackBar.setIndeterminate(true);
        loopbackStatus.setText("Preparing 1-click browser sign-in…");
        bodyCards.show(bodyHost, (supportsDeviceFallback && !forceDeviceCode) ? "loopback" : "guided");

        String cid = clientIdField.getText().trim();
        boolean remember = rememberBox.isSelected();
        boolean useDevice = forceDeviceCode;
        activeTask = worker.submit(() -> {
            try {
                runner.run(cid, remember, useDevice, this::handleInstructionOffEdt);
                if (closed.get() || Thread.currentThread().isInterrupted()) return;
                succeeded = true;
                SwingUtilities.invokeLater(() -> {
                    if (closed.get()) return;
                    waitingBar.setIndeterminate(false);
                    waitingBar.setValue(100);
                    loopbackBar.setIndeterminate(false);
                    loopbackBar.setValue(100);
                    statusLabel.setText("Signed in! Continuing…");
                    loopbackStatus.setText("Signed in! Continuing…");
                    closeCleanly();
                });
            } catch (Throwable t) {
                if (closed.get() || Thread.currentThread().isInterrupted()) return;
                FriendlyError friendly = explainError(t);
                SwingUtilities.invokeLater(() -> {
                    if (closed.get()) return;
                    if (friendly.needsClientId) {
                        setupNote.setText(friendly.explanation);
                        bodyCards.show(bodyHost, "setup");
                        clientIdField.requestFocusInWindow();
                    } else {
                        errorTitle.setText(friendly.title);
                        errorBody.setText(friendly.explanation);
                        if (friendly.helpLabel != null && friendly.helpUrl != null) {
                            activeHelpUrl = friendly.helpUrl;
                            errorHelpBtn.setText(friendly.helpLabel);
                            errorHelpBtn.setVisible(true);
                        } else {
                            activeHelpUrl = "";
                            errorHelpBtn.setVisible(false);
                        }
                        errorFallbackBtn.setVisible(supportsDeviceFallback && !forceDeviceCode);
                        bodyCards.show(bodyHost, "error");
                    }
                });
            }
        });
    }

    private void handleInstructionOffEdt(String message) {
        if (closed.get() || message == null || message.trim().isEmpty()) return;
        String trimmed = message.trim();
        if (trimmed.startsWith(LOOPBACK_PREFIX)) {
            String url = trimmed.substring(LOOPBACK_PREFIX.length()).trim();
            if (!isAllowedMicrosoftUrl(url)) return;
            SwingUtilities.invokeLater(() -> {
                if (closed.get()) return;
                activeUrl = url;
                bodyCards.show(bodyHost, "loopback");
                loopbackStatus.setText("Browser opened — finish signing in with Microsoft. This window closes automatically.");
                if (!autoOpenedForAttempt) {
                    autoOpenedForAttempt = true;
                    browserOpener.accept(activeUrl);
                }
            });
            return;
        }
        DevicePrompt prompt = parseDevicePrompt(trimmed);
        SwingUtilities.invokeLater(() -> {
            if (closed.get()) return;
            if (!prompt.verificationUrl.isEmpty()) activeUrl = prompt.verificationUrl;
            if (!prompt.userCode.isEmpty()) {
                bodyCards.show(bodyHost, "guided");
                activeCode = prompt.userCode;
                codeField.setText(prompt.userCode);
                copyCodeBtn.setEnabled(true);
                boolean copied = copyToClipboard(prompt.userCode);
                clipboardHint.setText(copied
                        ? "✓ Code automatically copied to your clipboard — just press Ctrl+V!"
                        : "Click Copy code and paste it on Microsoft's page.");
                copyCodeBtn.setText(copied ? "Copied ✓" : "Copy code");
                if (!autoOpenedForAttempt) {
                    autoOpenedForAttempt = true;
                    browserOpener.accept(activeUrl);
                }
                statusLabel.setText("Waiting for you to finish signing in on Microsoft's page…");
            } else {
                statusLabel.setText(prompt.rawMessage);
                loopbackStatus.setText(prompt.rawMessage);
            }
        });
    }

    boolean isSucceeded() { return succeeded; }
    String chosenClientId() { return clientIdField.getText().trim(); }
    boolean isRememberSelected() { return rememberBox.isSelected(); }

    private void cancelAndClose() {
        succeeded = false;
        closeCleanly();
    }

    private void closeCleanly() {
        if (closed.compareAndSet(false, true)) {
            Future<?> task = activeTask;
            if (task != null) task.cancel(true);
            worker.shutdownNow();
            dispose();
        }
    }

    static DevicePrompt parseDevicePrompt(String message) {
        String raw = message == null ? "" : message.trim();
        String url = DEFAULT_LOGIN_URL;
        Matcher um = URL_PATTERN.matcher(raw);
        if (um.find()) {
            String candidate = um.group().replaceAll("[.,;:!?)]+$", "");
            if (isAllowedMicrosoftUrl(candidate)) url = candidate;
        }
        String code = "";
        Matcher cm = CODE_AFTER_WORD.matcher(raw);
        if (cm.find()) {
            code = cm.group(1).toUpperCase(Locale.ROOT);
        } else {
            Matcher sm = STANDALONE_CODE.matcher(raw);
            if (sm.find()) code = sm.group(1).toUpperCase(Locale.ROOT);
        }
        return new DevicePrompt(url, code, raw);
    }

    static boolean isAllowedMicrosoftUrl(String url) {
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            return host.equals("microsoft.com") || host.endsWith(".microsoft.com")
                    || host.equals("microsoftonline.com") || host.endsWith(".microsoftonline.com")
                    || host.equals("live.com") || host.endsWith(".live.com")
                    || host.equals("aka.ms");
        } catch (Exception ignored) {
            return false;
        }
    }

    static FriendlyError explainError(Throwable t) {
        String msg = t == null || t.getMessage() == null ? "" : t.getMessage();
        String lower = msg.toLowerCase(Locale.ROOT);
        if (lower.contains("client id")) {
            return new FriendlyError("Microsoft Client ID needed",
                    "Enter a valid Microsoft App Client ID to connect to Microsoft's login page.",
                    null, null, true);
        }
        if (lower.contains("entitlement") || lower.contains("ownership")) {
            return new FriendlyError("Minecraft: Java Edition not found on this account",
                    "This Microsoft account does not own Minecraft: Java Edition. "
                            + "Click Try again and sign in with the Microsoft account you used to buy Minecraft.",
                    "Open minecraft.net", "https://www.minecraft.net", false);
        }
        if (lower.contains("xbox profile")) {
            return new FriendlyError("Free Xbox profile required",
                    "Microsoft requires a free Xbox profile before signing into Minecraft. "
                            + "Sign in once on xbox.com, pick a gamertag, then click Try again.",
                    "Open xbox.com", "https://www.xbox.com", false);
        }
        if (lower.contains("child account") || lower.contains("family organizer")) {
            return new FriendlyError("Family approval required",
                    "This Microsoft child account needs permission from a family organizer in Xbox Family Settings before launching Minecraft.",
                    "Xbox Family Settings", "https://account.microsoft.com/family", false);
        }
        if (lower.contains("expired") || lower.contains("cancelled")) {
            return new FriendlyError("Sign-in code expired or cancelled",
                    "No problem — click Try again to get a fresh one-time code and open Microsoft's login page.",
                    null, null, false);
        }
        if (lower.contains("unknownhost") || lower.contains("connect") || lower.contains("timeout") || lower.contains("network")) {
            return new FriendlyError("Could not reach Microsoft",
                    "Please check your internet connection and click Try again.",
                    null, null, false);
        }
        return new FriendlyError("Sign-in didn't finish",
                msg.isEmpty() ? "Something interrupted Microsoft sign-in. Click Try again." : msg,
                null, null, false);
    }

    private static JLabel stepLabel(String text) {
        JLabel label = new JLabel(text);
        label.putClientProperty("html.disable", Boolean.TRUE);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 11.5f));
        label.setForeground(DashboardTheme.textPrimary());
        return label;
    }

    private static boolean copyToClipboard(String text) {
        try {
            if (GraphicsEnvironment.isHeadless()) return false;
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void openUrlSafely(String url) {
        try {
            if (url == null || !url.startsWith("https://") || GraphicsEnvironment.isHeadless()) return;
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception ignored) {
        }
    }
}
