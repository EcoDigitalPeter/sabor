package com.ottimizo.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
    String status,
    String code,
    String message,
    T data,
    List<FieldErrorDto> fieldErrors
) {

    /**
     * Erro de um campo especifico (validacao de corpo do pedido). {@code field}
     * mantem o caminho tecnico (ex. {@code ingredients[4].quantity}) — serve
     * so para o frontend localizar o campo/linha, nunca e mostrado tal e qual
     * ao utilizador. {@code message} ja vem em portugues, pronta a mostrar.
     */
    public record FieldErrorDto(String field, String message) {
    }

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>("success", null, null, data, null);
    }

    public static ApiResponse<Void> success() {
        return new ApiResponse<>("success", null, null, null, null);
    }

    public static ApiResponse<Void> error(String code, String message) {
        return new ApiResponse<>("error", code, message, null, null);
    }

    public static ApiResponse<Void> error(String code, String message, List<FieldErrorDto> fieldErrors) {
        return new ApiResponse<>("error", code, message, null, fieldErrors);
    }
}
