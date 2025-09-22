package WebhookApp.service;



import WebhookApp.dto.FinalQueryRequest;
import WebhookApp.dto.GenerateWebhookRequest;
import WebhookApp.dto.GenerateWebhookResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class WebhookFlowService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(WebhookFlowService.class);

    private final RestTemplate restTemplate;

    @Value("${app.name}")
    private String appName;

    @Value("${app.regNo}")
    private String regNo;

    @Value("${app.email}")
    private String appEmail;

    @Value("${endpoints.generateWebhook}")
    private String generateWebhookUrl;

    @Value("${endpoints.defaultTestWebhook:}")
    private String defaultTestWebhook;

    public WebhookFlowService(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("Starting webhook flow for name={}, regNo={}", appName, regNo);
        try {
            // 1) call generateWebhook
            GenerateWebhookRequest req = new GenerateWebhookRequest(appName, regNo, appEmail);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<GenerateWebhookRequest> entity = new HttpEntity<>(req, headers);

            log.info("Calling generateWebhook: {}", generateWebhookUrl);
            ResponseEntity<GenerateWebhookResponse> resp = restTemplate.exchange(
                    generateWebhookUrl, HttpMethod.POST, entity, GenerateWebhookResponse.class);

            if (resp.getStatusCode() != HttpStatus.OK && resp.getStatusCode() != HttpStatus.CREATED) {
                log.error("generateWebhook returned status {}", resp.getStatusCode());
                return;
            }
            GenerateWebhookResponse body = resp.getBody();
            if (body == null) {
                log.error("generateWebhook returned empty body");
                return;
            }
            String webhookUrl = body.getWebhook();
            String accessToken = body.getAccessToken();

            if ((webhookUrl == null || webhookUrl.isBlank()) && (defaultTestWebhook != null && !defaultTestWebhook.isBlank())) {
                log.warn("Response webhook is empty; falling back to defaultTestWebhook from properties");
                webhookUrl = defaultTestWebhook;
            }

            log.info("Received webhookUrl={}, accessToken present={}", webhookUrl, accessToken != null);

            // 2) compute final SQL based on regNo parity
            String finalQuery = computeFinalQueryFromRegNo(regNo);
            log.info("Computed finalQuery: {}", finalQuery);

            // 3) send final query to webhook url with JWT in Authorization header
            if (webhookUrl == null || webhookUrl.isBlank()) {
                log.error("No webhook URL available to send final query");
                return;
            }
            HttpHeaders headers2 = new HttpHeaders();
            headers2.setContentType(MediaType.APPLICATION_JSON);

            // Use Bearer prefix for JWT (most APIs expect "Authorization: Bearer <token>")
            if (accessToken != null && !accessToken.isBlank()) {
                headers2.set("Authorization", "Bearer " + accessToken);
            } else {
                log.warn("No access token provided by generateWebhook response; no Authorization header will be set");
            }

            FinalQueryRequest finalReq = new FinalQueryRequest(finalQuery);
            HttpEntity<FinalQueryRequest> finalEntity = new HttpEntity<>(finalReq, headers2);

            log.info("Posting finalQuery to webhook: {}", webhookUrl);
            try {
                ResponseEntity<String> finalResp = restTemplate.exchange(webhookUrl, HttpMethod.POST, finalEntity, String.class);
                log.info("Final submission status: {}, body: {}", finalResp.getStatusCode(), finalResp.getBody());
            } catch (HttpStatusCodeException ex) {
                log.error("Submission failed. status={}, body={}", ex.getStatusCode(), ex.getResponseBodyAsString());
            }
        } catch (HttpStatusCodeException ex) {
            log.error("HTTP error while calling generateWebhook: status={}, body={}", ex.getStatusCode(), ex.getResponseBodyAsString());
        } catch (Exception e) {
            log.error("Unexpected error in webhook flow", e);
        }
    }

    private String computeFinalQueryFromRegNo(String regNo) {
        /*
         * Determine odd/even based on last numeric chunk of regNo.
         * If odd -> Question 1 (we have SQL)
         * If even -> placeholder (replace with actual Question 2 SQL if available)
         */
        try {
            Pattern p = Pattern.compile("(\\d+)$");
            Matcher m = p.matcher(regNo.trim());
            if (m.find()) {
                String numeric = m.group(1);
                int val = Integer.parseInt(numeric);
                boolean odd = (val % 2 != 0);
                if (odd) {
                    // Question 1 SQL (from the provided PDF / earlier solution)
                    return "SELECT P.AMOUNT AS SALARY, CONCAT(E.FIRST_NAME, ' ', E.LAST_NAME) AS NAME, " +
                            "TIMESTAMPDIFF(YEAR, E.DOB, CURDATE()) AS AGE, D.DEPARTMENT_NAME " +
                            "FROM PAYMENTS P " +
                            "JOIN EMPLOYEE E ON P.EMP_ID = E.EMP_ID " +
                            "JOIN DEPARTMENT D ON E.DEPARTMENT = D.DEPARTMENT_ID " +
                            "WHERE DAY(P.PAYMENT_TIME) <> 1 " +
                            "ORDER BY P.AMOUNT DESC LIMIT 1";
                } else {
                    // Placeholder for Question 2 - replace this with actual SQL for Question 2 if you have it.
                    return "/* Question 2 SQL not provided - replace with real query */ SELECT 1";
                }
            } else {
                log.warn("No numeric suffix in regNo '{}', defaulting to Question 1", regNo);
                return "SELECT P.AMOUNT AS SALARY, CONCAT(E.FIRST_NAME, ' ', E.LAST_NAME) AS NAME, " +
                        "TIMESTAMPDIFF(YEAR, E.DOB, CURDATE()) AS AGE, D.DEPARTMENT_NAME " +
                        "FROM PAYMENTS P " +
                        "JOIN EMPLOYEE E ON P.EMP_ID = E.EMP_ID " +
                        "JOIN DEPARTMENT D ON E.DEPARTMENT = D.DEPARTMENT_ID " +
                        "WHERE DAY(P.PAYMENT_TIME) <> 1 " +
                        "ORDER BY P.AMOUNT DESC LIMIT 1";
            }
        } catch (Exception e) {
            log.error("Failed to compute final query from regNo", e);
            return "SELECT 1"; // safe fallback
        }
    }
}

