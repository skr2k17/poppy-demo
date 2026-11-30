package com.museatlas.poppy.simulation;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Re-run the simulation on demand and fetch the last report. */
@RestController
@RequestMapping("/api/demo")
public class DemoController {

    private final DemoSimulationRunner runner;

    public DemoController(DemoSimulationRunner runner) {
        this.runner = runner;
    }

    @PostMapping("/run")
    public DemoReport run() {
        return runner.runAll();
    }

    @GetMapping("/report")
    public ResponseEntity<DemoReport> report() {
        DemoReport report = runner.lastReport();
        return report == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(report);
    }
}
