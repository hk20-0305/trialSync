package com.trialsync.backend;

import com.trialsync.backend.TrialSyncApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("it")
public abstract class BaseIntegrationTest {

    static {
        // Delegates to the application's loader so tests resolve .env exactly like the
        // running app does (walking up from the working directory), instead of having a
        // second copy of the lookup that can silently drift from production behaviour.
        TrialSyncApplication.loadDotenv();
    }
}
