package com.planet.evolution.api;

import java.util.List;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.planet.evolution.service.SaveSlotService;

/** SQLite 多槽位存档管理接口。 */
@RestController
@RequestMapping("/api/saves")
public class SaveSlotController {

    private final SaveSlotService saveSlotService;

    public SaveSlotController(SaveSlotService saveSlotService) {
        this.saveSlotService = saveSlotService;
    }

    @GetMapping
    public List<SaveSlotService.SaveSlotMeta> listSaves() {
        return saveSlotService.listSlots();
    }

    @PostMapping
    public SaveSlotService.CreateSlotResponse createSave(@RequestBody(required = false) CreateSaveRequest request) {
        String name = request == null ? null : request.name();
        return saveSlotService.createSlot(name);
    }

    @PostMapping("/{id}/load")
    public SaveSlotService.LoadSlotResponse loadSave(@PathVariable long id) {
        return saveSlotService.loadSlot(id);
    }

    @DeleteMapping("/{id}")
    public SaveSlotService.DeleteSlotResponse deleteSave(@PathVariable long id) {
        return saveSlotService.deleteSlot(id);
    }

    public record CreateSaveRequest(String name) {
    }
}
