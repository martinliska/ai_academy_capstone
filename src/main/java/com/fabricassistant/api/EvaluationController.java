package com.fabricassistant.api;

import com.fabricassistant.eval.EvaluationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Runs the golden evaluation set against the live configuration (synchronous: minutes with local models). */
@RestController
@RequestMapping("/api/v1/eval")
public class EvaluationController {

    private final EvaluationService evaluation;

    public EvaluationController(EvaluationService evaluation) {
        this.evaluation = evaluation;
    }

    @PostMapping("/run")
    public EvaluationService.Report run(@RequestParam(required = false) Integer max) {
        return evaluation.run(max);
    }
}
