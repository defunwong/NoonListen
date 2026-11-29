package com.ponyvoyage.noonlisten;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 37)
public class NapAcceptanceTest {
    @Test public void plansAndInterruptionCases() {
        NapRulesCheck.main(new String[0]);
    }

    @Test public void existingLibrarySurvivesUpgradeAndReload() throws Exception {
        LibraryUpgradeCheck.main(new String[0]);
    }
}
