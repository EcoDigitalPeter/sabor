package com.ottimizo.common.error;

import com.ottimizo.common.api.ApiResponse;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);


    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<ApiResponse<Void>> handleService(ServiceException ex) {
        return ResponseEntity
            .status(ex.code().status())
            .body(ApiResponse.error(ex.code().name(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidBody(MethodArgumentNotValidException ex) {
        List<ApiResponse.FieldErrorDto> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
            .map(error -> new ApiResponse.FieldErrorDto(error.getField(), error.getDefaultMessage()))
            .toList();
        return validation(fieldErrors);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraint(ConstraintViolationException ex) {
        List<ApiResponse.FieldErrorDto> fieldErrors = ex.getConstraintViolations().stream()
            .map(violation -> new ApiResponse.FieldErrorDto(violation.getPropertyPath().toString(), violation.getMessage()))
            .toList();
        return validation(fieldErrors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return validation("Corpo do pedido invalido, mal formado ou com um valor fora do enum esperado.");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        return ResponseEntity
            .status(ErrorCode.LSA020_IMPORT_INVALID_FILE.status())
            .body(ApiResponse.error(ErrorCode.LSA020_IMPORT_INVALID_FILE.name(), "Ficheiro excede o limite de 5 MB."));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrity(DataIntegrityViolationException ex) {
        log.error("Violacao de integridade de dados", ex);
        String detail = ex.getMostSpecificCause().getMessage();
        String message = detail != null && detail.contains("foreign key")
            ? "Nao e possivel concluir esta operacao porque este registo esta a ser usado noutro local."
            : "Ja existe um registo com esses dados.";
        return ResponseEntity
            .status(ErrorCode.LSA006_DUPLICATE.status())
            .body(ApiResponse.error(ErrorCode.LSA006_DUPLICATE.name(), message));
    }

    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    public ResponseEntity<ApiResponse<Void>> handleForbidden(Exception ex) {
        return ResponseEntity
            .status(ErrorCode.LSA004_FORBIDDEN.status())
            .body(ApiResponse.error(ErrorCode.LSA004_FORBIDDEN.name(), ErrorCode.LSA004_FORBIDDEN.defaultMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnknown(Exception ex) {
        log.error("Unhandled exception", ex);
        return ResponseEntity
            .status(ErrorCode.LSA099_INTERNAL.status())
            .body(ApiResponse.error(ErrorCode.LSA099_INTERNAL.name(), ErrorCode.LSA099_INTERNAL.defaultMessage()));
    }

    private ResponseEntity<ApiResponse<Void>> validation(String message) {
        String detail = message == null || message.isBlank()
            ? ErrorCode.LSA001_VALIDATION.defaultMessage()
            : message;
        return ResponseEntity
            .status(ErrorCode.LSA001_VALIDATION.status())
            .body(ApiResponse.error(ErrorCode.LSA001_VALIDATION.name(), detail));
    }

    /**
     * Mensagem de topo generica ("Verifique os campos assinalados.") — nunca a
     * concatenacao tecnica campo+indice+mensagem em ingles do Bean Validation.
     * O frontend usa {@code fieldErrors} para mostrar cada mensagem junto ao
     * campo/linha correspondente.
     */
    private ResponseEntity<ApiResponse<Void>> validation(List<ApiResponse.FieldErrorDto> fieldErrors) {
        if (fieldErrors.isEmpty()) {
            return validation((String) null);
        }
        return ResponseEntity
            .status(ErrorCode.LSA001_VALIDATION.status())
            .body(ApiResponse.error(ErrorCode.LSA001_VALIDATION.name(), "Verifique os campos assinalados.", fieldErrors));
    }
}
