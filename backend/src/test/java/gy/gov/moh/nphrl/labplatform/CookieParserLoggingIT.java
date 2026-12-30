package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.tomcat.util.http.MimeHeaders;
import org.apache.tomcat.util.http.Rfc6265CookieProcessor;
import org.apache.tomcat.util.http.ServerCookies;
import org.apache.tomcat.util.http.parser.Cookie;
import org.apache.tomcat.util.log.UserDataHelper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

/**
 * Row (l) of the table of known lines (plan M2.6c, Amendment 13, correction 4), through Tomcat's REAL cookie parser,
 * called as the connector calls it: {@code Request.parseCookies} hands the request's headers to the context's cookie
 * processor, {@link Rfc6265CookieProcessor#parseCookieHeader(MimeHeaders, ServerCookies)}, which calls
 * {@code Cookie.parseCookie} for each {@code Cookie} header. Tomcat 11.0.27 logs an invalid cookie through
 * {@code java.util.logging} on {@code org.apache.tomcat.util.http.parser.Cookie} with the offending part of the header
 * in its text, so the line reaches logback through Spring Boot's bridge; the logging is initialised by a bare Spring
 * Boot start, as at production startup (as in {@code LoggingRedactionIT}).
 *
 * <p><b>The suppression interval, made deterministic.</b> {@code Cookie} holds one static {@link UserDataHelper}
 * (mode {@code INFO_THEN_DEBUG} by default): it logs at INFO when {@code lastInfoTime + suppressionTime <= now}, then
 * sets {@code lastInfoTime} to now; within the interval (one day by default) it logs at DEBUG, which the level floor
 * refuses, so nothing is written. Another test in this JVM may already have started an interval. Before each header
 * that must be logged, this test sets the helper's private {@code lastInfoTime} back to 0, which is exactly the state
 * "the interval has passed"; a header parsed without that reset falls inside the interval.
 *
 * <p>Every line of that logger is the fixed text {@code [invalid cookie header: content withheld]}, and no character
 * sequence of any cookie (names, values, the session-shaped secret) is in the output. All values are synthetic.
 */
@ExtendWith(OutputCaptureExtension.class)
class CookieParserLoggingIT {

    static final String FIXED = "[invalid cookie header: content withheld]";

    /** Session-shaped: what a session cookie's value looks like. Made up. */
    static final String SESSION_SECRET = "ZZ0F1E2D3C4B5A69788796A5B4C3D2E1F0";

    /** A value holding {@code ]} and then the secret: no boundary search could be trusted here. */
    static final String BRACKET_THEN_SECRET = "ZZsession=ZZabc] JSESSIONID=" + SESSION_SECRET;

    /** Several cookies in one header, two of them invalid (a comma, and a space after a value). */
    static final String SEVERAL = "ZZtheme=ZZlight; ZZbad=ZZx,ZZy; ZZlang=ZZen; ZZtoken=ZZtok] ZZafter=ZZmore";

    /** A second malformed header, parsed after the interval. */
    static final String LATER = "ZZlater=ZZone\\two";

    static final List<String> COOKIE_TEXTS = List.of(
            SESSION_SECRET,
            "ZZsession",
            "ZZabc",
            "JSESSIONID",
            "ZZtheme",
            "ZZlight",
            "ZZbad",
            "ZZx",
            "ZZlang",
            "ZZtoken",
            "ZZtok",
            "ZZafter",
            "ZZmore",
            "ZZlater",
            "ZZone");

    @Test
    void everyLineOfTheCookieParserIsTheFixedTextAndNoCookieIsWritten(CapturedOutput output) throws Exception {
        try (ConfigurableApplicationContext context = start()) {
            int start = output.getAll().length();

            afterTheInterval();
            parse(BRACKET_THEN_SECRET);
            afterTheInterval();
            parse(SEVERAL);
            // Within the interval: DEBUG, refused by the floor, so no line at all.
            parse(BRACKET_THEN_SECRET);
            afterTheInterval();
            parse(LATER);

            String written = output.getAll().substring(start);
            assertThat(countOf(written, FIXED))
                    .as("one fixed line per header parsed after the interval (not vacuous: the parser did log)")
                    .isEqualTo(3);
            for (String cookie : COOKIE_TEXTS) {
                assertThat(written).as("the output holds %s", cookie).doesNotContain(cookie);
            }
            assertThat(written)
                    .doesNotContain("A cookie header was received")
                    .doesNotContain("further occurrences of this error");
        }
    }

    /** One {@code Cookie} header through the cookie processor, as the connector's request hands it over. */
    private static void parse(String header) {
        MimeHeaders headers = new MimeHeaders();
        byte[] bytes = header.getBytes(StandardCharsets.ISO_8859_1);
        headers.addValue("Cookie").setBytes(bytes, 0, bytes.length);
        new Rfc6265CookieProcessor().parseCookieHeader(headers, new ServerCookies(4));
    }

    /** Puts the parser's suppression interval behind us: the state of a helper whose interval has passed. */
    private static void afterTheInterval() throws ReflectiveOperationException {
        Field helperField = Cookie.class.getDeclaredField("invalidCookieLog");
        helperField.setAccessible(true);
        UserDataHelper helper = (UserDataHelper) helperField.get(null);
        Field lastInfoTime = UserDataHelper.class.getDeclaredField("lastInfoTime");
        lastInfoTime.setAccessible(true);
        lastInfoTime.setLong(helper, 0L);
    }

    private static int countOf(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            count++;
        }
        return count;
    }

    /** A bare start: no configuration files and no beans, so only Spring Boot's logging initialisation runs. */
    private static ConfigurableApplicationContext start() {
        SpringApplication application = new SpringApplication(LoggingOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        return application.run(
                "--spring.profiles.active=test", "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
    }

    @Configuration(proxyBeanMethods = false)
    static class LoggingOnly {}
}
