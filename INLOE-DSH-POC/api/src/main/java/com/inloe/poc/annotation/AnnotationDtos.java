package com.inloe.poc.annotation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** 企业标注清单的请求/响应模型。 */
public final class AnnotationDtos {

    private AnnotationDtos() {
    }

    public record CreateProfileRequest(
            @NotBlank @Size(max = 128) String name,
            @NotBlank @Pattern(regexp = "GROUP|ENTERPRISE") String scopeLevel,
            @Size(max = 512) String description,
            @Size(max = 26) String copyFromId,
            @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal minAmount,
            @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal maxAmount) {
    }

    public record UpdateProfileRequest(
            @Size(min = 1, max = 128) String name,
            @Size(max = 512) String description,
            @Pattern(regexp = "ACTIVE|INACTIVE") String status,
            @Size(max = 300) List<@Valid Item> items,
            @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal minAmount,
            @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal maxAmount) {
    }

    public record Item(
            @Size(max = 26) String itemId,
            @NotBlank @Size(max = 64) String group,
            @Size(max = 64) String clause,
            @NotBlank @Size(max = 2000) String content,
            @Size(max = 128) String consequence,
            @Size(max = 512) String keywords,
            Boolean enabled,
            Integer sortOrder) {
    }

    public record ReplaceItemsRequest(
            @NotNull @Size(max = 300) List<@Valid Item> items) {
    }

    public record PublishRequest(
            @Size(max = 512) String changeNote) {
    }

    public record ReviewRequest(
            @Size(max = 512) String comment) {
    }

    public record StatusRequest(
            @NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {
    }

    public record ImportRequest(
            @NotBlank @Size(max = 128) String name,
            @NotBlank @Pattern(regexp = "GROUP|ENTERPRISE") String scopeLevel,
            @NotBlank @Pattern(regexp = "md|csv") String format,
            @NotBlank @Size(max = 2_000_000) String content,
            @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal minAmount,
            @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal maxAmount) {
    }

    public record ProjectBindingRequest(
            @NotBlank @Size(max = 26) String profileId) {
    }
}
