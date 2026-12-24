package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import jakarta.servlet.http.HttpServletResponse;
import java.io.OutputStream;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Planted controller (the fresh reading before round 3, suggestion 8): handlers that write their own body through the
 * servlet response and through an output stream, where no answer type says what is written.
 */
@RestController
public class WritesItsOwnBody {

    @GetMapping("/planted/own")
    void own(HttpServletResponse response) {}

    @GetMapping("/planted/stream")
    void stream(OutputStream out) {}
}
