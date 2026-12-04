package coachless.ui;

import coachless.GameSessionFramework.Network.PortMapper;
import coachless.GameSessionFramework.session.GameSession;
import coachless.data.CombatWatcher;
import coachless.data.CurrentRun;
import coachless.data.GameData;
import coachless.data.Json;
import coachless.data.ModInstaller;
import coachless.data.LiveRunModel;
import coachless.data.Names;
import coachless.multiplayer.MultiplayerController;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.awt.image.BufferedImage;
import java.util.Map;

public class LivePanel extends JPanel implements MultiplayerController.Listener {
    private static final Color ACCENT = new Color(0x7C9CFF);

    private final LiveRunModel runModel;
    private final JLabel runLine = new JLabel(" ");
    private final JLabel status = new JLabel(" ");
    // one PlayerView per player in the run (1 in single player, up to 4 in multiplayer)
    private final JPanel playersBox = new JPanel() {
        @Override
        public Dimension getMaximumSize() {   // grow wider with the window, but never taller than needed
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    };
    private final List<PlayerView> playerViews = new ArrayList<>();
    // Co-op fights when the run shown above isn't this run (like when you joined without a session, so there's
    // no multiplayer save on this PC): everyone's side of the fight goes here instead
    private final JPanel teamBox = new JPanel() {
        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    };
    private long lastSharedSave = -1;   // saveTime of the last run the host sent to the other players
    private final CombatWatcher combatWatcher = new CombatWatcher();
    private final BattleView battle = new BattleView(combatWatcher, new ModInstaller());

    //  multiplayer
    private static final String CARD_OFF = "off";
    private static final String CARD_SETUP = "setup";
    private static final String CARD_SESSION = "session";

    private final MultiplayerController multiplayer = new MultiplayerController(this);

    private final JRadioButton singleBtn = new JRadioButton("Single player", true);
    private final JRadioButton multiBtn = new JRadioButton("Multiplayer");
    private final CardLayout multiCards = new CardLayout();
    private final JPanel multiArea = new JPanel(multiCards);

    private final JTextField nameField = new JTextField("Player", 12);
    private final JTextField hostPortField = new JTextField("5555", 5);
    private final JButton hostBtn = new JButton("Host game");
    private final JTextField joinAddressField = new JTextField(12);
    private final JTextField joinPortField = new JTextField("5555", 5);
    private final JTextField joinCodeField = new JTextField(8);
    private final JButton joinBtn = new JButton("Join game");

    private final JLabel codeLabel = new JLabel("-");
    private final JLabel addressLabel = new JLabel("-");
    private final JLabel playersCountLabel = new JLabel("Players");
    private final JLabel sessionStatus = new JLabel(" ");
    private final DefaultListModel<String> playersModel = new DefaultListModel<>();
    private final JList<String> playersList = new JList<>(playersModel);
    private String inviteText = "";
    private final JLabel publicLabel = new JLabel("-");
    private final JLabel publicNote = new JLabel(" ");
    private String localInvite = "";   // invite text using the same-network address

    public LivePanel(LiveRunModel runModel) {
        super(new BorderLayout(0, 8));
        this.runModel = runModel;
        setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        // one line: "Live Run   Ascension 10 - Act 1 (...)   In a room: normal fight"
        JLabel title = new JLabel("Live Run");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));
        status.setForeground(UIManager.getColor("Label.disabledForeground"));

        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 0));
        header.setOpaque(false);
        header.add(title);
        header.add(runLine);
        header.add(status);
        header.setMaximumSize(new Dimension(Integer.MAX_VALUE, header.getPreferredSize().height));

        playersBox.setOpaque(false);
        teamBox.setOpaque(false);
        teamBox.setVisible(false);
        JPanel multi = buildMultiplayerPanel();

        JPanel content = new Content();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);
        for (JComponent c : new JComponent[] { header, battle, teamBox, playersBox, multi }) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
        }
        content.add(header);
        content.add(Box.createVerticalStrut(8));
        content.add(battle);
        content.add(Box.createVerticalStrut(10));
        content.add(teamBox);
        content.add(playersBox);
        content.add(Box.createVerticalStrut(10));
        content.add(multi);

        JScrollPane scroll = new JScrollPane(content);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.getViewport().setOpaque(false);
        scroll.setOpaque(false);
        add(scroll, BorderLayout.CENTER);
        
        // grow/shrink everything with the window, so it all fits without scrolling
        scroll.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                double s = Math.min(scroll.getWidth() / 1100.0, scroll.getHeight() / 750.0);
                if (battle.setScale(Math.max(0.75, Math.min(1.6, s)))) {
                    for (PlayerView v : playerViews) v.relics.rescale();
                    refresh();
                }
            }
        });

        runModel.addListener(this::refresh);
        combatWatcher.addListener(this::placePlayerCombat);
        refresh();
    }

    // Everything on this tab. In a co-op fight it's never wider than the window, so players side by side wrap
    // their cards instead of being cut off.
    private class Content extends JPanel implements Scrollable {
        @Override public boolean getScrollableTracksViewportWidth() {
            return battle.playerPanels().size() > 1 || viewportBigger(true);
        }
        @Override public boolean getScrollableTracksViewportHeight() { return viewportBigger(false); }

        // A plain panel is stretched to fill the window when it's smaller, so the header's buttons stay on the
        // right. Keep doing that, and only scroll when the content is bigger than the window.
        private boolean viewportBigger(boolean width) {
            if (!(getParent() instanceof JViewport viewport)) return false;
            return width ? viewport.getWidth() > getPreferredSize().width
                    : viewport.getHeight() > getPreferredSize().height;
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(16, visible.height - 16);
        }
    }

    // Redraws everything from whichever run the model says we should show
    private void refresh() {
        CurrentRun run = runModel.current();
        if (run == null) {
            runLine.setText(" ");
            status.setText(emptyMessage());
            syncPlayerViews(0);
            placePlayerCombat();
            return;
        }

        String act = "Act " + (run.actIndex + 1) + " (" + Names.PrettyPrint(run.actId) + ")";
        runLine.setText("Ascension " + run.ascension + "  -  " + act + (run.multiplayer ? "  -  " + run.players.size() + " players" : ""));

        CurrentRun.Point here = run.currentPoint();
        String type = here == null ? "" : here.type();
        switch (run.phase()) {
            case REWARDS:
                status.setText("Fight finished - reward screen open");
                break;
            case IN_ROOM:
                status.setText("In a room: " + roomName(type));
                break;
            default:
                status.setText("On the map (last room: " + roomName(type) + ")");
        }

        battle.setAscension(run.ascension);
        syncPlayerViews(run.players.size());
        for (int i = 0; i < run.players.size(); i++) {
            playerViews.get(i).update(run, run.players.get(i), type);
        }
        placePlayerCombat();
        shareWithParty(run);
    }

        // Puts your hand/piles/HP from the live fight under your own player (the one playing the fight's character)
    // In co-op, everyone's goes under their own player.
    private void placePlayerCombat() {
        List<BattleView.PlayerPanel> panels = battle.playerPanels();
        if (panels.size() > 1) {
            placeTeam(panels);
            return;
        }
        teamBox.removeAll();
        teamBox.setVisible(false);
        playersBox.setVisible(true);

        JComponent side = battle.playerPanel();
        String fighter = battle.fightCharacter();
        PlayerView target = null;
        for (PlayerView v : playerViews) {
            if (fighter != null && fighter.equals(GameData.bareId(v.characterId))) {
                target = v;
                break;
            }
        }
        if (target == null && !playerViews.isEmpty()) target = playerViews.get(0);

        for (PlayerView v : playerViews) {
            for (Component c : v.combatSlot.getComponents()) {
                if (v != target || c != side) v.combatSlot.remove(c);   // also teammates left from a co-op fight
            }
        }
        if (target == null) {
            if (side.getParent() != null) side.getParent().remove(side);
        } else if (side.getParent() != target.combatSlot) {
            target.combatSlot.add(side, BorderLayout.CENTER);
        }
        playersBox.revalidate();
        playersBox.repaint();
    }

    // Players are matched by net id, because two of them can be the same character.
    private void placeTeam(List<BattleView.PlayerPanel> panels) {
        List<PlayerView> views = new ArrayList<>();   // same order as panels
        for (BattleView.PlayerPanel p : panels) {
            for (PlayerView v : playerViews) if (v.is(p.netId())) views.add(v);
        }
        boolean sameRun = views.size() == panels.size() && playerViews.size() == panels.size();
        playersBox.setVisible(sameRun);
        teamBox.setVisible(!sameRun);
        if (sameRun) {
            teamBox.removeAll();
            for (int i = 0; i < panels.size(); i++) show(views.get(i).combatSlot, panels.get(i).panel());
        } else {
            for (PlayerView v : playerViews) v.combatSlot.removeAll();
            List<Component> wanted = new ArrayList<>();
            for (BattleView.PlayerPanel p : panels) wanted.add(p.panel());
            if (!wanted.equals(List.of(teamBox.getComponents()))) {
                teamBox.removeAll();
                teamBox.setLayout(new GridLayout(0, 2, 12, 12));
                for (Component c : wanted) teamBox.add(c);
            }
        }
        for (JComponent box : new JComponent[] { playersBox, teamBox }) {
            box.revalidate();
            box.repaint();
        }
    }

    // Makes this the only thing in the slot (adding it here takes it out of wherever it was)
    private static void show(JPanel slot, JComponent panel) {
        if (slot.getComponentCount() == 1 && slot.getComponent(0) == panel) return;
        slot.removeAll();
        slot.add(panel, BorderLayout.CENTER);
    }

    // Host only: when the game saves a new version of the run, send it to everyone else
    private void shareWithParty(CurrentRun run) {
        if (runModel.mode() == LiveRunModel.Mode.MULTI_HOST && run.saveTime != lastSharedSave) {
            lastSharedSave = run.saveTime;
            multiplayer.shareRun(run.rawJson);
        }
    }

    private String emptyMessage() {
        switch (runModel.mode()) {
            case MULTI_IDLE:
                return "Host or join a session below to see a multiplayer run.";
            case MULTI_HOST:
                return "No multiplayer run found. Add the folder that holds current_run_mp.save.";
            case MULTI_CLIENT:
                return "Waiting for the host to share the run...";
            default:
                return "No active run found. Add the folder that holds current_run.save.";
        }
    }

    // Makes sure there is exactly one PlayerView per player, laid out in up to 2 columns
    private void syncPlayerViews(int count) {
        if (playerViews.size() == count) {
            return;
        }
        playersBox.removeAll();
        playerViews.clear();
        playersBox.setLayout(new GridLayout(0, Math.max(1, Math.min(2, count)), 12, 12));
        for (int i = 0; i < count; i++) {
            PlayerView v = new PlayerView();
            playerViews.add(v);
            playersBox.add(v);
        }
        playersBox.revalidate();
        playersBox.repaint();
    }

    private static void updatePotionCard(PotionCard card, CurrentRun run, CurrentRun.PlayerInfo p, String type) {
        double normal = run.potionChance(p, false);
        double elite = run.potionChance(p, true);
        if (Double.isNaN(normal)) {
            card.show("Potion chance", "-", "This save file doesn't have the potion chance.", "", Double.NaN);
            return;
        }
        String both = "Normal fight " + fmt(normal) + "    -    Elite fight " + fmt(elite);

        switch (run.phase()) {
            case REWARDS:
                // The game updates chance after the reward screen
                card.show("Fight finished", "Rewards pending",
                        "The chance updates after the reward screen (it was " + fmt(normal) + " before this fight).",
                        "Next fight: " + fmt(clamp(normal + 0.10)) + " if no potion dropped, "
                                + fmt(clamp(normal - 0.10)) + " if one did.",
                        Double.NaN);
                return;
            case IN_ROOM:
                switch (type) {
                    case "monster":
                        card.show("This combat (normal fight)", fmt(normal),
                                "Base chance from your recent fights.", both, normal);
                        return;
                    case "elite":
                        card.show("This combat (elite)", fmt(elite),
                                "Base " + fmt(normal) + " + " + fmt(CurrentRun.ELITE_BONUS) + " elite bonus.",
                                both, elite);
                        return;
                    case "boss":
                        card.show("This combat (boss)", fmt(normal),
                                "Boss fights: any special rules aren't included.", both, normal);
                        return;
                    case "unknown":
                        card.show("This room (?)", fmt(normal),
                                "If it turns out to be a fight, this is the normal-fight chance.", both, normal);
                        return;
                    default:
                        card.show("Next combat", fmt(normal),
                                "This room isn't a fight. Chance for your next normal fight.", both, normal);
                        return;
                }
            default:
                card.show("Next combat", fmt(normal),
                        "Chance for your next normal fight. Elites get +" + fmt(CurrentRun.ELITE_BONUS) + ".",
                        both, normal);
        }
    }


    // ================= Multiplayer UI =================

    private JPanel buildMultiplayerPanel() {
        ButtonGroup group = new ButtonGroup();
        group.add(singleBtn);
        group.add(multiBtn);
        singleBtn.addActionListener(e -> onModeChanged());
        multiBtn.addActionListener(e -> onModeChanged());

        JPanel modeRow = row(new JLabel("Mode:"), singleBtn, multiBtn);

        multiArea.add(new JPanel(), CARD_OFF);
        multiArea.add(buildSetupCard(), CARD_SETUP);
        multiArea.add(buildSessionCard(), CARD_SESSION);
        multiCards.show(multiArea, CARD_OFF);

        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.setOpaque(false);
        panel.add(modeRow, BorderLayout.NORTH);
        panel.add(multiArea, BorderLayout.CENTER);
        return panel;
    }

    // host or join
    private JPanel buildSetupCard() {
        hostBtn.addActionListener(e -> onHostClicked());
        joinBtn.addActionListener(e -> onJoinClicked());

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(BorderFactory.createTitledBorder("Multiplayer"));
        card.add(row(new JLabel("Your name:"), nameField));
        card.add(row(new JLabel("Host a game - port:"), hostPortField, hostBtn));
        card.add(row(new JLabel("Join a game - address:"), joinAddressField,
                new JLabel("port:"), joinPortField,
                new JLabel("code:"), joinCodeField, joinBtn));
        return card;
    }

    // code, address, player list, leave
    private JPanel buildSessionCard() {
        codeLabel.setFont(codeLabel.getFont().deriveFont(Font.BOLD, 18f));

        JButton copyBtn = new JButton("Copy invite");
        copyBtn.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(inviteText), null));
        JButton leaveBtn = new JButton("Leave session");
        leaveBtn.addActionListener(e -> onLeaveClicked());

        JPanel info = new JPanel(new GridLayout(3, 2, 8, 2));
        info.add(new JLabel("Session code:"));
        info.add(codeLabel);
        info.add(new JLabel("Same network:"));
        info.add(addressLabel);
        info.add(new JLabel("Over the internet:"));
        info.add(publicLabel);
        JPanel infoBox = new JPanel(new BorderLayout(0, 4));
        infoBox.add(info, BorderLayout.NORTH);
        infoBox.add(publicNote, BorderLayout.CENTER);

        JPanel players = new JPanel(new BorderLayout(0, 2));
        players.add(playersCountLabel, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(playersList);
        scroll.setPreferredSize(new Dimension(200, 80));
        players.add(scroll, BorderLayout.CENTER);

        JPanel bottom = row(copyBtn, leaveBtn, sessionStatus);

        JPanel card = new JPanel(new BorderLayout(0, 6));
        card.setBorder(BorderFactory.createTitledBorder("Multiplayer session"));
        card.add(infoBox, BorderLayout.NORTH);
        card.add(players, BorderLayout.CENTER);
        card.add(bottom, BorderLayout.SOUTH);
        return card;
    }

    private static JPanel row(Component... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        for (Component c : parts) {
            p.add(c);
        }
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private void onModeChanged() {
        if (multiBtn.isSelected()) {
            multiCards.show(multiArea, multiplayer.isInSession() ? CARD_SESSION : CARD_SETUP);
            runModel.setMode(multiplayer.isHosting() ? LiveRunModel.Mode.MULTI_HOST
                    : multiplayer.isConnected() ? LiveRunModel.Mode.MULTI_CLIENT
                    : LiveRunModel.Mode.MULTI_IDLE);
        } else {
            if (multiplayer.isInSession()) {
                multiplayer.leaveSession();
            }
            multiCards.show(multiArea, CARD_OFF);
            runModel.setMode(LiveRunModel.Mode.SINGLE);   // back to singleplayer 
        }
    }

    private void onHostClicked() {
        String name = readName();
        Integer port = readPort(hostPortField);
        if (name == null || port == null) return;
        try {
            multiplayer.hostGame(name, port); // onHosting() switches the card
        } catch (IOException ex) {
            showError("Could not start hosting: " + ex.getMessage());
        }
    }

    private void onJoinClicked() {
        String name = readName();
        Integer port = readPort(joinPortField);
        String address = joinAddressField.getText().trim();
        String code = joinCodeField.getText().trim().toUpperCase();
        if (name == null || port == null) return;
        if (address.isEmpty() || code.isEmpty()) {
            showError("Enter the host's address and the session code.");
            return;
        }

        joinBtn.setEnabled(false);
        // not on the Swing thread because it is slow
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                multiplayer.joinGame(address, port, code, name);
                return null;
            }

            @Override
            protected void done() {
                joinBtn.setEnabled(true);
                try {
                    get();
                    runModel.setMode(LiveRunModel.Mode.MULTI_CLIENT);   // show the host's run, not local files
                    showSession(code, address + ":" + port,
                            "Join my STS Coachless game - address " + address
                                    + ", port " + port + ", code " + code);
                    publicLabel.setText("(only the host needs this)");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    showError("Could not join: " + cause.getMessage());
                }
            }
        }.execute();
    }

    private void onLeaveClicked() {
        multiplayer.leaveSession();
        playersModel.clear();
        multiCards.show(multiArea, CARD_SETUP);
        runModel.setMode(LiveRunModel.Mode.MULTI_IDLE);
    }

    private void showSession(String code, String address, String invite) {
        codeLabel.setText(code);
        addressLabel.setText(address);
        inviteText = invite;
        localInvite = invite;
        publicLabel.setText("-");
        publicNote.setText(" ");
        multiBtn.setSelected(true);
        multiCards.show(multiArea, CARD_SESSION);
    }

    private String readName() {
        String name = nameField.getText().trim().replace(",", "");
        if (name.isEmpty()) {
            showError("Enter your name first.");
            return null;
        }
        return name;
    }

    private Integer readPort(JTextField field) {
        try {
            int port = Integer.parseInt(field.getText().trim());
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException ignored) {
        }
        showError("Enter a port between 1 and 65535.");
        return null;
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "Multiplayer", JOptionPane.ERROR_MESSAGE);
    }


    @Override
    public void onStatusChanged(String s) {
        sessionStatus.setText(s);
    }

    @Override
    public void onPlayersChanged(List<String> names) {
        playersModel.clear();
        for (int i = 0; i < names.size(); i++) {
            playersModel.addElement(i == 0 ? names.get(i) + " (host)" : names.get(i));
        }
        playersCountLabel.setText("Players (" + names.size() + "/" + GameSession.MAX_PLAYERS + ")");
    }

    @Override
    public void onHosting(String code, String address, int port) {
        showSession(code, address + ":" + port,
                "Join my STS Coachless game - address " + address
                        + ", port " + port + ", code " + code);
        lastSharedSave = -1;   // make sure the first run gets sent
        runModel.setMode(LiveRunModel.Mode.MULTI_HOST);   // read current_run_mp.save
    }

    @Override
    public void onPortMapping(PortMapper.Result r) {
        String pub = r.publicAddress();
        publicLabel.setText(pub == null ? "unknown" : pub);
        // <html> makes the label wrap long messages instead of stretching the window
        publicNote.setText("<html><body style='width:380px'>" + escape(r.message()) + "</body></html>");
        if (r.ok() && pub != null) {
            inviteText = localInvite + " (same network) | over the internet: " + pub;
        } else if (pub != null) {
            inviteText = localInvite + " (same network). Public address " + pub
                    + " only works once port " + r.port() + " is forwarded.";
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    @Override
    public void onDisconnected(String reason) {
        runModel.setMode(LiveRunModel.Mode.MULTI_IDLE);
        playersModel.clear();
        multiCards.show(multiArea, CARD_SETUP);
        JOptionPane.showMessageDialog(this, reason, "Disconnected", JOptionPane.WARNING_MESSAGE);
    }

    @Override
    public void onRunReceived(String json) {
        runModel.setRemoteRun(json);   // host sent a new copy of the run
    }

    @Override
    public void onMessageReceived(String message) {
        // not used yet
    }

    private static String roomName(String type) {
        switch (type) {
            case "monster": return "normal fight";
            case "elite": return "elite fight";
            case "boss": return "boss fight";
            case "rest_site": return "rest site";
            case "shop": return "shop";
            case "treasure": return "treasure";
            case "unknown": return "? room";
            case "ancient": return "start (Neow / ancient)";
            default: return "unknown";
        }
    }

    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }

    private static String fmt(double chance) {
        if (Double.isNaN(chance)) return "-";
        double pct = chance * 100;
        return Math.abs(pct - Math.round(pct)) < 0.05
                ? String.format("%d%%", Math.round(pct))
                : String.format("%.1f%%", pct);
    }

    // One player's section: potion chance (small), name/HP/gold, potions held, relics
    private static class PlayerView extends JPanel {
        private final PotionCard card = new PotionCard();
        private final JLabel header = new JLabel(" ");
        private final JPanel potions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        final RelicsPanel relics = new RelicsPanel();
        final JPanel combatSlot = new JPanel(new BorderLayout());   // your side of the fight goes here
        String characterId = "";
        double netId;

        // The save's ids are read as doubles, so compare it the same way
        boolean is(String id) {
            return id.matches("\\d+") && Double.parseDouble(id) == netId;
        }

        PlayerView() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setOpaque(false);
            header.setFont(header.getFont().deriveFont(Font.BOLD, 14f));
            potions.setOpaque(false);
            combatSlot.setOpaque(false);
            for (JComponent c : new JComponent[] { potions, relics, combatSlot }) {
                c.setAlignmentX(Component.LEFT_ALIGNMENT);
            }
            add(potions);
            add(Box.createVerticalStrut(6));
            add(relics);
            add(Box.createVerticalStrut(6));
            add(combatSlot);
        }

        void update(CurrentRun run, CurrentRun.PlayerInfo p, String roomType) {
            characterId = p.characterId();
            netId = p.netId();
            header.setFont(header.getFont().deriveFont(Font.BOLD, BattleView.pt(14f)));
            header.setText(Names.PrettyPrint(characterId) + "  -  HP " + p.hp() + "/" + p.maxHp()
                    + "  -  Gold " + p.gold());
            updatePotions(p);
            relics.setRelics(p.relicsIds(), characterId);
            updatePotionCard(card, run, p, roomType);
        }

        // potion pictures (hover for what they do), then empty slots
        private void updatePotions(CurrentRun.PlayerInfo p) {
            potions.removeAll();
            potions.add(header);
            potions.add(Box.createHorizontalStrut(8));
            for (String id : p.potions()) potions.add(new PotionIcon(id));
            for (int i = p.potions().size(); i < p.potionSlots(); i++) potions.add(new PotionIcon(null));
            potions.add(Box.createHorizontalStrut(10));
            potions.add(card);
            potions.setMaximumSize(new Dimension(Integer.MAX_VALUE, potions.getPreferredSize().height));
            potions.revalidate();
            potions.repaint();
        }
    }

    // One potion picture from /images/potions/, or an empty slot when id is null
    private static class PotionIcon extends JComponent {
        private final int SIZE = BattleView.px(28);
        private final BufferedImage img;
        private final String name;

        PotionIcon(String id) {
            setPreferredSize(new Dimension(SIZE, SIZE));
            if (id == null) {
                img = null;
                name = null;
                setToolTipText("Empty potion slot");
                return;
            }
            Map<String, Object> info = GameData.potion(id);
            name = Json.str(info, "name", Names.PrettyPrint(id));
            img = GameImages.get("potions", GameData.imageName(info, id), GameData.bareId(id).toLowerCase());
            setToolTipText(GameText.tooltip(name, Json.str(info, "rarity", ""), Json.str(info, "description", "")));
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (name == null) {
                g.setColor(new Color(255, 255, 255, 40));
                g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[] {3f, 3f}, 0f));
                g.drawOval(BattleView.px(4), BattleView.px(4), SIZE - BattleView.px(8), SIZE - BattleView.px(8));
            } else if (!GameImages.draw(g, img, 0, 0, SIZE, SIZE)) {
                g.setColor(ACCENT);
                g.fillOval(BattleView.px(4), BattleView.px(4), SIZE - BattleView.px(8), SIZE - BattleView.px(8));
                g.setColor(Color.BLACK);
                g.setFont(getFont().deriveFont(Font.BOLD, BattleView.pt(12f)));
                String s = name.substring(0, 1);
                FontMetrics fm = g.getFontMetrics();
                g.drawString(s, (SIZE - fm.stringWidth(s)) / 2, (SIZE + fm.getAscent() - fm.getDescent()) / 2);
            }
            g.dispose();
        }
    }

    // Small potion-drop chance pill that sits next to the potion slots. Hover it for the details.
    private static class PotionCard extends JComponent {
        private String title = "", big = "", line1 = "", line2 = "";
        private double fraction = Double.NaN;

        PotionCard() {
            setPreferredSize(new Dimension(120, 26));
        }

        // sizes at the current window scale
        private static int H() { return BattleView.px(26); }
        private static int BAR() { return BattleView.px(46); }

        void show(String title, String big, String line1, String line2, double fraction) {
            this.title = title;
            this.big = big;
            this.line1 = line1;
            this.line2 = line2;
            this.fraction = fraction;
            setToolTipText("<html><b>Potion drop chance - " + escape(title) + "</b><br>" + escape(line1)
                    + (line2.isEmpty() ? "" : "<br>" + escape(line2)) + "</html>");
            FontMetrics fm = getFontMetrics(getFont().deriveFont(Font.BOLD, BattleView.pt(13f)));
            int w = BattleView.px(12) + getFontMetrics(getFont().deriveFont(BattleView.pt(11f))).stringWidth("Drop")
                    + BattleView.px(6) + fm.stringWidth(big)
                    + (Double.isNaN(fraction) ? 0 : BattleView.px(8) + BAR()) + BattleView.px(12);
            setPreferredSize(new Dimension(w, H()));
            revalidate();
            repaint();
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int H = H(), BAR = BAR();
            int y = (getHeight() - H) / 2;
            g.setColor(UIManager.getColor("Panel.background").brighter());
            g.fillRoundRect(0, y, getWidth(), H, H, H);

            int x = BattleView.px(12), mid = y + H / 2;
            g.setFont(getFont().deriveFont(BattleView.pt(11f)));
            g.setColor(UIManager.getColor("Label.disabledForeground"));
            FontMetrics fm = g.getFontMetrics();
            g.drawString("Drop", x, mid + (fm.getAscent() - fm.getDescent()) / 2);
            x += fm.stringWidth("Drop") + BattleView.px(6);

            g.setFont(getFont().deriveFont(Font.BOLD, BattleView.pt(13f)));
            g.setColor(UIManager.getColor("Label.foreground"));
            fm = g.getFontMetrics();
            g.drawString(big, x, mid + (fm.getAscent() - fm.getDescent()) / 2);
            x += fm.stringWidth(big) + BattleView.px(8);

            if (!Double.isNaN(fraction)) {
                g.setColor(new Color(0, 0, 0, 70));
                g.fillRoundRect(x, mid - BattleView.px(3), BAR, BattleView.px(6), BattleView.px(6), BattleView.px(6));
                g.setColor(ACCENT);
                g.fillRoundRect(x, mid - BattleView.px(3), (int) (BAR * Math.max(0, Math.min(1, fraction))), BattleView.px(6), BattleView.px(6), BattleView.px(6));
            }
            g.dispose();
        }
    }
}