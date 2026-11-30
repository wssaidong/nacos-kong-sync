package io.github.wssaidong.nacossync.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class ApiResponseTest {

    @Test
    void okCarriesDataWithZeroCode() {
        ApiResponse<String> response = ApiResponse.ok("payload");

        assertThat(response.success()).isTrue();
        assertThat(response.code()).isZero();
        assertThat(response.message()).isNull();
        assertThat(response.data()).isEqualTo("payload");
    }

    @Test
    void errorCarriesCodeAndMessageWithoutData() {
        ApiResponse<Void> response = ApiResponse.error(422, "bad request");

        assertThat(response.success()).isFalse();
        assertThat(response.code()).isEqualTo(422);
        assertThat(response.message()).isEqualTo("bad request");
        assertThat(response.data()).isNull();
    }

    @Test
    void notImplementedReturns501Envelope() {
        ResponseEntity<ApiResponse<Void>> entity = ApiResponses.notImplemented();

        assertThat(entity.getStatusCode()).isEqualTo(HttpStatus.NOT_IMPLEMENTED);
        assertThat(entity.getBody()).isNotNull();
        assertThat(entity.getBody().code()).isEqualTo(501);
        assertThat(entity.getBody().success()).isFalse();
    }

    @Test
    void unexpectedExceptionsBecome500Envelope() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ResponseEntity<ApiResponse<Void>> entity =
                handler.handleUnexpected(new IllegalStateException("boom"));

        assertThat(entity.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(entity.getBody().code()).isEqualTo(500);
        assertThat(entity.getBody().message()).contains("IllegalStateException");
    }
}
