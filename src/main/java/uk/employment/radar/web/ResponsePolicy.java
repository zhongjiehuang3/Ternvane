package uk.employment.radar.web;

import jakarta.servlet.*;
import jakarta.servlet.http.*;

import java.io.IOException;

public final class ResponsePolicy implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var http = (HttpServletResponse) response;
        http.setHeader("X-Content-Type-Options", "nosniff");
        http.setHeader("X-Frame-Options", "DENY");
        http.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
        http.setHeader(
                "Content-Security-Policy",
                "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline';"
                        + " img-src 'self' data: blob:; font-src 'self'; connect-src 'self';"
                        + " base-uri 'self'; frame-ancestors 'none'; form-action 'self';"
                        + " object-src 'none'");
        String path = ((HttpServletRequest) request).getRequestURI();
        http.setHeader(
                "Cache-Control",
                path.contains("/assets/vendor/")
                        ? "public, max-age=900"
                        : path.contains("/assets/") ? "no-cache" : "no-store");
        chain.doFilter(request, response);
    }
}
