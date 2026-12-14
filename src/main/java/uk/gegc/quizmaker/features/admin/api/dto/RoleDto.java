package uk.gegc.quizmaker.features.admin.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Set;

@Schema(name = "RoleDto", description = "Role with permissions and user count")
public record RoleDto(
    @Schema(description = "Role ID", example = "1")
    Long roleId,
    
    @Schema(description = "Role name", example = "ADMIN")
    String roleName,
    
    @Schema(description = "Role description", example = "Administrator role with full access")
    String description,
    
    @Schema(description = "Whether this is a default role assigned to new users", example = "false")
    boolean isDefault,
    
    @Schema(description = "Current permission names. TRANSCRIPTION_CREATE is an independent initial grant "
            + "on the five built-in roles. It grants no quiz creation or access to another owner's recording. "
            + "Revoking it from a role survives policy reconciliation. Another assigned role may still grant it.")
    Set<String> permissions,
    
    @Schema(description = "Number of users with this role", example = "5")
    int userCount
) {}
