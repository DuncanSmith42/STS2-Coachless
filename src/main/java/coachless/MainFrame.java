package coachless;

import coachless.data.CurrentRunFileType;
import coachless.data.GlobalStats;
import coachless.data.LiveRunModel;
import coachless.data.PersonalStats;
import coachless.data.SaveFileManager;
import coachless.ui.ComparePanel;
import coachless.ui.LivePanel;
import coachless.ui.SourcesBar;
import coachless.ui.MapPanel;
import coachless.ui.CardStatsPanel;
import coachless.ui.MonsterPanel;
import coachless.ui.RelicStatsPanel;
import coachless.data.ProgressFileType;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Dimension;

// not used after being able to scan history files
// card stats from save file

public class MainFrame extends JFrame {

    public MainFrame() {
        super("STS Coachless");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setPreferredSize(new Dimension(1280, 720));

        // the added folders are for Live Run and Map; the stats use the profiles picked in the Profiles menu
        SaveFileManager saves = new SaveFileManager(new ProgressFileType(), new CurrentRunFileType());
        PersonalStats personal = new PersonalStats();
        LiveRunModel runModel = new LiveRunModel(saves);   // picks which run Live Run + Map show

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Compare", new ComparePanel(personal, new GlobalStats()));
        tabs.addTab("Monsters", new MonsterPanel());
        tabs.addTab("Cards", new CardStatsPanel());
        tabs.addTab("Relics", new RelicStatsPanel());
        tabs.addTab("Live Run", new LivePanel(runModel));
        tabs.addTab("Map", new MapPanel(runModel));

        add(new SourcesBar(saves), BorderLayout.NORTH);
        add(tabs, BorderLayout.CENTER);
        SourcesBar.installFileDrop((JComponent) getContentPane(), saves);
        
        pack();
        setLocationRelativeTo(null);
    }
}
