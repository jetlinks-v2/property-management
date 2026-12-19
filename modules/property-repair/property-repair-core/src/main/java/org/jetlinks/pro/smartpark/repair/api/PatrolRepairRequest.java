package org.jetlinks.pro.smartpark.repair.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PatrolRepairRequest(@NotBlank @Size(max = 64) String categoryId,
                                  @NotBlank @Size(max = 64) String levelId,
                                  @NotBlank @Size(max = 800) String content,
                                  @Size(max = 500) String note) {}
