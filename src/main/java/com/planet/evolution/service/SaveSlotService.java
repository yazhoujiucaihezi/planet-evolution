package com.planet.evolution.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.ws.WorldBroadcaster;

/**
 * SQLite 多槽位存档服务：复用 {@link SaveService} 的完整快照序列化/反序列化，
 * 数据保存在 gitignored 的 {@code saves/planet-evolution.db}。
 */
@Service
public class SaveSlotService {

    private static final Logger log = LoggerFactory.getLogger(SaveSlotService.class);
    public static final Path DEFAULT_DB_PATH = Path.of("saves", "planet-evolution.db");
    private static final DateTimeFormatter LABEL_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    public record SaveSlotMeta(long id, String name, int year, String era, int civCount, String createdAt) {
    }

    public record CreateSlotResponse(boolean ok, SaveSlotMeta slot, String message) {
    }

    public record LoadSlotResponse(boolean ok, String message, SaveSlotMeta slot) {
    }

    public record DeleteSlotResponse(boolean ok, String message) {
    }

    private final Path dbPath;
    private final String jdbcUrl;
    private final SaveService saveService;
    private final EvolutionEngine engine;
    private final WorldMapper worldMapper;
    private final WorldBroadcaster broadcaster;

    @Autowired
    public SaveSlotService(SaveService saveService, EvolutionEngine engine,
            WorldMapper worldMapper, WorldBroadcaster broadcaster) {
        this(DEFAULT_DB_PATH, saveService, engine, worldMapper, broadcaster);
    }

    public SaveSlotService(Path dbPath, SaveService saveService, EvolutionEngine engine,
            WorldMapper worldMapper, WorldBroadcaster broadcaster) {
        this.dbPath = dbPath == null ? DEFAULT_DB_PATH : dbPath;
        this.jdbcUrl = "jdbc:sqlite:" + this.dbPath.toAbsolutePath();
        this.saveService = saveService;
        this.engine = engine;
        this.worldMapper = worldMapper;
        this.broadcaster = broadcaster;
        initSchema();
    }

    private void initSchema() {
        try {
            Path parent = dbPath.toAbsolutePath().getParent();
            if (parent != null && !Files.isDirectory(parent)) {
                Files.createDirectories(parent);
            }
            try (Connection conn = DriverManager.getConnection(jdbcUrl);
                 Statement stmt = conn.createStatement()) {
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS save_slots (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            name TEXT NOT NULL,
                            year INTEGER NOT NULL,
                            era TEXT NOT NULL,
                            civ_count INTEGER NOT NULL,
                            payload TEXT NOT NULL,
                            created_at TEXT NOT NULL
                        )
                        """);
            }
        } catch (Exception e) {
            log.error("初始化 SQLite 存档库 {} 失败：{}", dbPath, e.getMessage(), e);
        }
    }

    /** 按最新优先列出所有存档槽位。 */
    public List<SaveSlotMeta> listSlots() {
        List<SaveSlotMeta> result = new ArrayList<>();
        String sql = "SELECT id, name, year, era, civ_count, created_at FROM save_slots ORDER BY id DESC";
        try (Connection conn = DriverManager.getConnection(jdbcUrl);
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(mapMeta(rs));
            }
        } catch (Exception e) {
            log.error("查询存档列表失败：{}", e.getMessage());
        }
        return result;
    }

    /** 将当前世界保存为一个新的 SQLite 存档槽位。 */
    public CreateSlotResponse createSlot(String rawName) {
        try {
            SaveService.WorldSave snap = saveService.exportSnapshot();
            String payload = saveService.exportSnapshotJson();
            int year = snap.year();
            String era = eraLabel(snap.currentEraIndex());
            int civCount = snap.civilizations() == null ? 0 : snap.civilizations().size();
            String name = (rawName == null || rawName.isBlank())
                    ? "第 " + year + " 年 · " + LocalDateTime.now().format(LABEL_TIME)
                    : rawName.trim();
            if (name.length() > 64) {
                name = name.substring(0, 64);
            }
            String createdAt = LocalDateTime.now().toString();

            String sql = """
                    INSERT INTO save_slots (name, year, era, civ_count, payload, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """;
            try (Connection conn = DriverManager.getConnection(jdbcUrl);
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, name);
                ps.setInt(2, year);
                ps.setString(3, era);
                ps.setInt(4, civCount);
                ps.setString(5, payload);
                ps.setString(6, createdAt);
                ps.executeUpdate();
                long id = 0L;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        id = keys.getLong(1);
                    }
                }
                SaveSlotMeta meta = new SaveSlotMeta(id, name, year, era, civCount, createdAt);
                log.info("已创建存档槽位 #{}「{}」（年份 {}，文明 {} 个）", id, name, year, civCount);
                return new CreateSlotResponse(true, meta, "存档已保存");
            }
        } catch (Exception e) {
            log.error("创建存档失败：{}", e.getMessage(), e);
            return new CreateSlotResponse(false, null, "保存失败：" + e.getMessage());
        }
    }

    /** 读取指定槽位并恢复到当前运行世界，随后通过 WebSocket 广播最新时钟与事件。 */
    public LoadSlotResponse loadSlot(long id) {
        if (id <= 0) {
            return new LoadSlotResponse(false, "存档 ID 无效", null);
        }
        String sql = "SELECT id, name, year, era, civ_count, payload, created_at FROM save_slots WHERE id = ?";
        try (Connection conn = DriverManager.getConnection(jdbcUrl);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new LoadSlotResponse(false, "找不到存档 #" + id, null);
                }
                SaveSlotMeta meta = mapMeta(rs);
                String payload = rs.getString("payload");
                saveService.importSnapshotJson(payload);

                if (broadcaster != null) {
                    broadcaster.broadcastTick(engine == null ? meta.year() : meta.year(),
                            engine == null ? meta.era() : engine.currentEra(),
                            worldMapper != null && worldMapper.selectPaused(),
                            worldMapper == null ? 1 : worldMapper.selectSpeed());
                    if (worldMapper != null) {
                        broadcaster.broadcastEvents(worldMapper.selectEventsAfter(null, 20));
                    }
                }
                log.info("已读取存档槽位 #{}「{}」（年份 {}）", meta.id(), meta.name(), meta.year());
                return new LoadSlotResponse(true, "已读取存档：" + meta.name(), meta);
            }
        } catch (Exception e) {
            log.error("读取存档 #{} 失败：{}", id, e.getMessage(), e);
            return new LoadSlotResponse(false, "读取失败：" + e.getMessage(), null);
        }
    }

    /** 删除指定存档槽位。 */
    public DeleteSlotResponse deleteSlot(long id) {
        if (id <= 0) {
            return new DeleteSlotResponse(false, "存档 ID 无效");
        }
        String sql = "DELETE FROM save_slots WHERE id = ?";
        try (Connection conn = DriverManager.getConnection(jdbcUrl);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            int affected = ps.executeUpdate();
            if (affected == 0) {
                return new DeleteSlotResponse(false, "找不到存档 #" + id);
            }
            return new DeleteSlotResponse(true, "存档已删除");
        } catch (Exception e) {
            log.error("删除存档 #{} 失败：{}", id, e.getMessage());
            return new DeleteSlotResponse(false, "删除失败：" + e.getMessage());
        }
    }

    private SaveSlotMeta mapMeta(ResultSet rs) throws Exception {
        return new SaveSlotMeta(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getInt("year"),
                rs.getString("era"),
                rs.getInt("civ_count"),
                rs.getString("created_at"));
    }

    private String eraLabel(int eraIndex) {
        if (engine != null) {
            String[] eras = engine.eras();
            if (eraIndex >= 0 && eraIndex < eras.length) {
                return eras[eraIndex];
            }
        }
        return com.planet.evolution.model.Civilization.ERAS[
                Math.max(0, Math.min(com.planet.evolution.model.Civilization.ERAS.length - 1, eraIndex))];
    }
}
