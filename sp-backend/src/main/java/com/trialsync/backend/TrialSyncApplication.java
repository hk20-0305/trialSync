package com.trialsync.backend;

import com.trialsync.backend.config.TrialSyncProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** Entry point for the TrialSync deterministic screening backend. */
@SpringBootApplication
@EnableConfigurationProperties(TrialSyncProperties.class)
public class TrialSyncApplication {

    /**
     * Copies entries from the nearest {@code .env} file into system properties so Spring's
     * {@code ${...}} placeholders (DATABASE_URL, DATABASE_POOL_SIZE, ...) resolve even when
     * the variables were never exported. The file is located by walking up from the working
     * directory, so the app starts from the repository root, from {@code sp-backend/} or from
     * {@code sp-backend/target/} alike. Real environment variables always win.
     */
    public static void loadDotenv() {
        java.io.File envFile = findEnvFile();
        if (envFile == null) {
            System.out.println("[TrialSync] No .env file found above the working directory; using process environment only.");
            return;
        }
        try (java.io.FileInputStream fis = new java.io.FileInputStream(envFile)) {
            java.util.Properties props = new java.util.Properties();
            props.load(fis);
            props.forEach((k, v) -> {
                String key = k.toString();
                String val = v.toString();
                if (System.getProperty(key) == null && System.getenv(key) == null) {
                    if ("DATABASE_URL".equals(key) && val.startsWith("postgres://")) {
                        val = "jdbc:postgresql://" + val.substring("postgres://".length());
                    }
                    System.setProperty(key, val);
                }
            });
            System.out.println("[TrialSync] Loaded environment overrides from " + envFile.getAbsolutePath());
        } catch (Exception e) {
            // Never abort startup: a deployment may supply everything through real env vars.
            System.err.println("[TrialSync] Could not read " + envFile.getAbsolutePath() + ": " + e.getMessage());
        }
    }

    /**
     * Walks up from the working directory and returns the first {@code .env} (or
     * {@code sp-backend/.env}) that sits inside a directory shaped like this project
     * (contains {@code sp-backend/}, {@code pom.xml} or {@code .gitignore}), so an
     * unrelated {@code .env} higher up the tree is never picked up.
     */
    static java.io.File findEnvFile() {
        java.io.File dir = new java.io.File("").getAbsoluteFile();
        for (int depth = 0; depth < 6 && dir != null; depth++) {
            boolean projectDir = new java.io.File(dir, "sp-backend").isDirectory()
                    || new java.io.File(dir, "pom.xml").isFile()
                    || new java.io.File(dir, ".gitignore").isFile();
            if (projectDir) {
                java.io.File direct = new java.io.File(dir, ".env");
                if (direct.isFile()) {
                    return direct;
                }
                java.io.File nested = new java.io.File(dir, "sp-backend" + java.io.File.separator + ".env");
                if (nested.isFile()) {
                    return nested;
                }
            }
            dir = dir.getParentFile();
        }
        return null;
    }

    public static void main(String[] args) {
        loadDotenv();
        SpringApplication.run(TrialSyncApplication.class, args);
    }
}
