package org.dr.controller;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class DashboardViewController {

    @GetMapping({"/", "/dashboard", "/dashboard/"})
    public String dashboard(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store, no-cache, must-revalidate, private");
        response.setHeader("Pragma", "no-cache");
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        return "forward:/dashboard/index.html";
    }

    @GetMapping("/favicon.ico")
    public String favicon() {
        return "forward:/dashboard/assets/app-icon-64.png";
    }
}
