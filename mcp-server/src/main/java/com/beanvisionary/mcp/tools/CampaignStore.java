package com.beanvisionary.mcp.tools;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Campaigns launched with an idempotency key, persisted in a JSON file ({@code app.campaigns.store}; a Docker volume
 * in the compose stack).
 * <p>
 * {@link #launchOnce} checks the key, launches and writes the file under one lock, and the campaign is returned only
 * after the file was replaced atomically. A repeated call with the same key (a redelivered or retried tool call, also
 * after a restart of tool-service or of this server) gets the campaign recorded the first time instead of a second
 * one. The lock is per process: a single server instance is assumed.
 */
@Component
public class CampaignStore {

    private static final Logger log = LoggerFactory.getLogger(CampaignStore.class);

    private final JsonMapper jsonMapper;
    private final Path file;
    private final Map<String, CampaignLaunchResult> byKey;

    public CampaignStore(JsonMapper jsonMapper, @Value("${app.campaigns.store:data/campaigns.json}") Path file) {
        this.jsonMapper = jsonMapper;
        this.file = file.toAbsolutePath();
        this.byKey = load();
        log.info("Campaign store {} ({} campaigns)", this.file, byKey.size());
    }

    /**
     * Returns the campaign launched with this key, or launches one and records it.
     *
     * @param launch validates the arguments and creates the campaign; if it throws, nothing is recorded
     * @return the campaign, with {@code replayed = true} if it had already been launched with this key
     */
    public synchronized CampaignLaunchResult launchOnce(String key, Supplier<CampaignLaunchResult> launch) {
        CampaignLaunchResult existing = byKey.get(key);
        if (existing != null) {
            return existing.asReplay();
        }
        CampaignLaunchResult created = launch.get();
        byKey.put(key, created);
        try {
            save();
        } catch (IOException | RuntimeException e) {
            byKey.remove(key);
            throw new IllegalStateException("the campaign could not be recorded", e);
        }
        return created;
    }

    private Map<String, CampaignLaunchResult> load() {
        if (!Files.exists(file)) {
            return new LinkedHashMap<>();
        }
        try {
            return jsonMapper.readValue(Files.readString(file), new TypeReference<LinkedHashMap<String, CampaignLaunchResult>>() {});
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the campaign store " + file, e);
        }
    }

    /** Writes a temporary file, flushes it to disk and moves it over the store, so a crash keeps one full version. */
    private void save() throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "campaigns", ".tmp");
        try {
            Files.writeString(tmp, jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(byKey));
            try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
