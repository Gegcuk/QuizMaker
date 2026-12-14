package uk.gegc.quizmaker.service.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gegc.quizmaker.features.admin.api.dto.CreateRoleRequest;
import uk.gegc.quizmaker.features.admin.api.dto.RoleDto;
import uk.gegc.quizmaker.features.admin.api.dto.UpdateRoleRequest;
import uk.gegc.quizmaker.features.admin.aplication.PermissionService;
import uk.gegc.quizmaker.features.admin.aplication.impl.RoleServiceImpl;
import uk.gegc.quizmaker.features.admin.application.RolePermissionAuditService;
import uk.gegc.quizmaker.features.admin.application.PolicyReconciliationService;
import uk.gegc.quizmaker.features.user.domain.model.Permission;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.model.Role;
import uk.gegc.quizmaker.features.user.domain.model.RoleName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.PermissionRepository;
import uk.gegc.quizmaker.features.user.domain.repository.RoleRepository;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.features.user.infra.mapping.RoleMapper;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;
import uk.gegc.quizmaker.shared.security.PermissionUtil;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RoleServiceImplTest {

    @Mock
    private RoleRepository roleRepository;

    @Mock
    private PermissionRepository permissionRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PermissionService permissionService;

    @Mock
    private RoleMapper roleMapper;

    @Mock
    private PolicyReconciliationService policyReconciliationService;

    @Mock
    private RolePermissionAuditService auditService;

    @Mock
    private PermissionUtil permissionUtil;

    @InjectMocks
    private RoleServiceImpl roleService;

    @Test
    @DisplayName("createRole: successfully creates new role")
    void createRole_success() {
        // Given
        CreateRoleRequest request = new CreateRoleRequest(
                "TEST_ROLE",
                "Test role description",
                false
        );

        when(roleRepository.existsByRoleName(request.roleName())).thenReturn(false);

        Role savedRole = Role.builder()
                .roleId(1L)
                .roleName(request.roleName())
                .description(request.description())
                .isDefault(request.isDefault())
                .permissions(new HashSet<>())
                .build();

        RoleDto expectedDto = new RoleDto(
                1L,
                request.roleName(),
                request.description(),
                request.isDefault(),
                new HashSet<>(),
                0
        );

        when(roleRepository.save(any(Role.class))).thenReturn(savedRole);
        when(roleMapper.toDto(savedRole)).thenReturn(expectedDto);
        when(permissionUtil.getCurrentUser()).thenReturn(null); // Mock current user as null for test

        // When
        RoleDto result = roleService.createRole(request);

        // Then
        assertNotNull(result);
        assertEquals(expectedDto, result);
        verify(roleRepository).existsByRoleName(request.roleName());
        verify(roleRepository).save(any(Role.class));
        verify(roleMapper).toDto(savedRole);
    }

    @Test
    @DisplayName("createRole: throws exception when role already exists")
    void createRole_alreadyExists() {
        // Given
        CreateRoleRequest request = new CreateRoleRequest(
                "EXISTING_ROLE",
                null,
                false
        );

        when(roleRepository.existsByRoleName(request.roleName())).thenReturn(true);

        // When & Then
        assertThrows(IllegalArgumentException.class, () ->
                roleService.createRole(request)
        );

        verify(roleRepository).existsByRoleName(request.roleName());
        verify(roleRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateRole: successfully updates role")
    void updateRole_success() {
        // Given
        Long roleId = 1L;
        UpdateRoleRequest request = new UpdateRoleRequest(
                "Updated description",
                true
        );

        Role existingRole = Role.builder()
                .roleId(roleId)
                .roleName("TEST_ROLE")
                .description("Old description")
                .isDefault(false)
                .build();

        RoleDto expectedDto = new RoleDto(
                roleId,
                "TEST_ROLE",
                request.description(),
                request.isDefault(),
                null,
                0
        );

        when(roleRepository.findById(roleId)).thenReturn(Optional.of(existingRole));
        when(roleRepository.save(any(Role.class))).thenReturn(existingRole);
        when(roleMapper.toDto(existingRole)).thenReturn(expectedDto);

        // When
        RoleDto result = roleService.updateRole(roleId, request);

        // Then
        assertEquals(expectedDto, result);
        assertEquals(request.description(), existingRole.getDescription());
        assertEquals(request.isDefault(), existingRole.isDefault());
        verify(roleRepository).findById(roleId);
        verify(roleRepository).save(existingRole);
    }

    @Test
    @DisplayName("updateRole: throws exception when role not found")
    void updateRole_notFound() {
        // Given
        Long roleId = 999L;
        UpdateRoleRequest request = new UpdateRoleRequest(null, false);

        when(roleRepository.findById(roleId)).thenReturn(Optional.empty());

        // When & Then
        assertThrows(ResourceNotFoundException.class, () ->
                roleService.updateRole(roleId, request)
        );

        verify(roleRepository).findById(roleId);
        verify(roleRepository, never()).save(any());
    }

    @Test
    @DisplayName("deleteRole: successfully deletes role when no users assigned")
    void deleteRole_success() {
        // Given
        Long roleId = 1L;
        Role role = Role.builder()
                .roleId(roleId)
                .roleName("TEST_ROLE")
                .users(new HashSet<>()) // Empty users set - role can be deleted
                .build();

        when(roleRepository.findByIdWithUsers(roleId)).thenReturn(Optional.of(role));
        when(permissionUtil.getCurrentUser()).thenReturn(null); // Mock current user as null for test

        // When
        roleService.deleteRole(roleId);

        // Then
        verify(roleRepository).findByIdWithUsers(roleId);
        verify(roleRepository).delete(role);
        verify(userRepository, never()).save(any(User.class)); // No users to update
    }

    @Test
    @DisplayName("deleteRole: throws exception when role has assigned users")
    void deleteRole_withAssignedUsers() {
        // Given
        Long roleId = 1L;
        Role role = Role.builder()
                .roleId(roleId)
                .roleName("TEST_ROLE")
                .users(new HashSet<>())
                .build();

        User user1 = new User();
        user1.setRoles(new HashSet<>(Set.of(role)));

        role.setUsers(Set.of(user1)); // Role has assigned users

        when(roleRepository.findByIdWithUsers(roleId)).thenReturn(Optional.of(role));

        // When & Then
        assertThrows(IllegalStateException.class, () ->
                roleService.deleteRole(roleId)
        );

        verify(roleRepository).findByIdWithUsers(roleId);
        verify(roleRepository, never()).delete(any());
    }

    @Test
    @DisplayName("getRoleById: returns role when found")
    void getRoleById_found() {
        // Given
        Long roleId = 1L;
        Role role = Role.builder()
                .roleId(roleId)
                .roleName("TEST_ROLE")
                .build();

        RoleDto expectedDto = new RoleDto(
                roleId,
                "TEST_ROLE",
                null,
                false,
                null,
                0
        );

        when(roleRepository.findByIdWithPermissions(roleId)).thenReturn(Optional.of(role));
        when(roleRepository.countUsersByRoleId(roleId)).thenReturn(0);
        when(roleMapper.toDto(role, 0)).thenReturn(expectedDto);

        // When
        RoleDto result = roleService.getRoleById(roleId);

        // Then
        assertEquals(expectedDto, result);
        verify(roleRepository).findByIdWithPermissions(roleId);
        verify(roleRepository).countUsersByRoleId(roleId);
        verify(roleMapper).toDto(role, 0);
    }

    @Test
    @DisplayName("getAllRoles: returns all roles")
    void getAllRoles() {
        // Given
        List<Role> roles = Arrays.asList(
                Role.builder().roleId(1L).roleName("ROLE1").build(),
                Role.builder().roleId(2L).roleName("ROLE2").build()
        );

        List<RoleDto> expectedDtos = Arrays.asList(
                new RoleDto(1L, "ROLE1", null, false, null, 0),
                new RoleDto(2L, "ROLE2", null, false, null, 0)
        );

        // Mock user counts query (returns roleId, userCount pairs)
        List<Object[]> userCounts = Arrays.asList(
                new Object[]{1L, 0L},
                new Object[]{2L, 0L}
        );

        when(roleRepository.findAllWithPermissions()).thenReturn(roles);
        when(roleRepository.findAllRoleUserCounts()).thenReturn(userCounts);
        when(roleMapper.toDto(roles.get(0), 0)).thenReturn(expectedDtos.get(0));
        when(roleMapper.toDto(roles.get(1), 0)).thenReturn(expectedDtos.get(1));

        // When
        List<RoleDto> result = roleService.getAllRoles();

        // Then
        assertEquals(2, result.size());
        verify(roleRepository).findAllWithPermissions();
        verify(roleRepository).findAllRoleUserCounts();
    }

    @Test
    @DisplayName("getRoleByName: returns role when found")
    void getRoleByName_found() {
        // Given
        RoleName roleName = RoleName.ROLE_USER;
        Role expectedRole = Role.builder()
                .roleId(1L)
                .roleName(roleName.name())
                .build();

        when(roleRepository.findByRoleNameWithPermissions(roleName.name())).thenReturn(Optional.of(expectedRole));

        // When
        Role result = roleService.getRoleByName(roleName);

        // Then
        assertEquals(expectedRole, result);
        verify(roleRepository).findByRoleNameWithPermissions(roleName.name());
    }

    @Test
    @DisplayName("assignRoleToUser: successfully assigns role to user")
    void assignRoleToUser_success() {
        // Given
        UUID userId = UUID.randomUUID();
        Long roleId = 1L;

        User user = new User();
        user.setId(userId);
        user.setRoles(new HashSet<>());

        Role role = Role.builder()
                .roleId(roleId)
                .roleName("TEST_ROLE")
                .build();

        when(userRepository.findByIdWithRoles(userId)).thenReturn(Optional.of(user));
        when(roleRepository.findById(roleId)).thenReturn(Optional.of(role));
        when(userRepository.save(any(User.class))).thenReturn(user);
        when(permissionUtil.getCurrentUser()).thenReturn(null); // Mock current user as null for test

        // When
        roleService.assignRoleToUser(userId, roleId);

        // Then
        assertTrue(user.getRoles().contains(role));
        verify(userRepository).findByIdWithRoles(userId);
        verify(roleRepository).findById(roleId);
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("removeRoleFromUser: successfully removes role from user")
    void removeRoleFromUser_success() {
        // Given
        UUID userId = UUID.randomUUID();
        Long roleId = 1L;

        Role role = Role.builder()
                .roleId(roleId)
                .roleName("TEST_ROLE")
                .build();

        User user = new User();
        user.setId(userId);
        user.setRoles(new HashSet<>(Set.of(role)));

        when(userRepository.findByIdWithRoles(userId)).thenReturn(Optional.of(user));
        when(roleRepository.findById(roleId)).thenReturn(Optional.of(role));
        when(userRepository.save(any(User.class))).thenReturn(user);
        when(permissionUtil.getCurrentUser()).thenReturn(null); // Mock current user as null for test

        // When
        roleService.removeRoleFromUser(userId, roleId);

        // Then
        assertFalse(user.getRoles().contains(role));
        verify(userRepository).findByIdWithRoles(userId);
        verify(roleRepository).findById(roleId);
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("getUserRoles: returns user's roles")
    void getUserRoles() {
        // Given
        UUID userId = UUID.randomUUID();
        Set<Role> expectedRoles = Set.of(
                Role.builder().roleId(1L).roleName("ROLE1").build(),
                Role.builder().roleId(2L).roleName("ROLE2").build()
        );

        User user = new User();
        user.setId(userId);
        user.setRoles(expectedRoles);

        when(userRepository.findByIdWithRoles(userId)).thenReturn(Optional.of(user));

        // When
        Set<Role> result = roleService.getUserRoles(userId);

        // Then
        assertEquals(expectedRoles, result);
        verify(userRepository).findByIdWithRoles(userId);
    }

    @Test
    @DisplayName("roleExists: returns true when role exists")
    void roleExists_true() {
        // Given
        String roleName = "EXISTING_ROLE";
        when(roleRepository.existsByRoleName(roleName)).thenReturn(true);

        // When
        boolean result = roleService.roleExists(roleName);

        // Then
        assertTrue(result);
        verify(roleRepository).existsByRoleName(roleName);
    }

    @Test
    @DisplayName("getDefaultRole: returns default role when exists")
    void getDefaultRole_exists() {
        // Given
        Role defaultRole = Role.builder()
                .roleId(1L)
                .roleName(RoleName.ROLE_USER.name())
                .isDefault(true)
                .build();

        when(roleRepository.findByIsDefaultTrueWithPermissions()).thenReturn(Optional.of(defaultRole));

        // When
        Role result = roleService.getDefaultRole();

        // Then
        assertEquals(defaultRole, result);
        verify(roleRepository).findByIsDefaultTrueWithPermissions();
        verify(roleRepository, never()).findByRoleNameWithPermissions(any());
    }

    @Test
    @DisplayName("getDefaultRole: falls back to ROLE_USER when no default")
    void getDefaultRole_fallback() {
        // Given
        Role userRole = Role.builder()
                .roleId(1L)
                .roleName(RoleName.ROLE_USER.name())
                .build();

        when(roleRepository.findByIsDefaultTrueWithPermissions()).thenReturn(Optional.empty());
        when(roleRepository.findByRoleNameWithPermissions(RoleName.ROLE_USER.name())).thenReturn(Optional.of(userRole));

        // When
        Role result = roleService.getDefaultRole();

        // Then
        assertEquals(userRole, result);
        verify(roleRepository).findByIsDefaultTrueWithPermissions();
        verify(roleRepository).findByRoleNameWithPermissions(RoleName.ROLE_USER.name());
    }

    @Test
    void fallbackSeedsTranscriptionLikeTheManifestAndRespectsSubsequentRevocation() throws Exception {
        var policy = new ObjectMapper().readTree(getClass().getResource("/policy/role-permission-manifest.json"));
        var permission = PermissionName.TRANSCRIPTION_CREATE;
        Map<String, Role> roles = new HashMap<>();
        when(policyReconciliationService.reconcileAll()).thenThrow(new IllegalStateException("Manifest unavailable"));
        when(roleRepository.existsByRoleName(anyString())).thenAnswer(i -> roles.containsKey(i.getArgument(0)));
        when(roleRepository.save(any(Role.class))).thenAnswer(i -> {
            Role role = i.getArgument(0);
            roles.put(role.getRoleName(), role);
            return role;
        });
        when(permissionService.getPermissionByName(anyString())).thenAnswer(i -> {
            var name = PermissionName.valueOf(i.getArgument(0, String.class));
            return Permission.builder().permissionName(name.name()).resource(name.getResource())
                    .action(name.getAction()).build();
        });
        roleService.initializeDefaultRolesAndPermissions();
        verify(permissionService).initializePermissions();
        assertEquals(5, roles.size());
        assertEquals(roles.size(), policy.path("roles").size());
        for (var role : RoleName.values()) {
            var names = policy.path("roles").path(role.name()).path("permissions");
            var manifest = new ArrayList<String>();
            names.forEach(node -> manifest.add(node.asText()));
            assertEquals(1, Collections.frequency(manifest, permission.name()));
            assertEquals(role != RoleName.ROLE_USER, manifest.contains("QUIZ_CREATE"));
            assertTrue(roles.get(role.name()).getPermissions()
                    .removeIf(p -> p.getPermissionName().equals(permission.name())));
        }
        when(roleRepository.findByRoleNameWithPermissions(anyString()))
                .thenAnswer(i -> Optional.ofNullable(roles.get(i.getArgument(0))));
        roleService.initializeDefaultRolesAndPermissions();
        verify(permissionService, times(2)).initializePermissions();
        verify(roleRepository, times(5)).findByRoleNameWithPermissions(anyString());
        assertTrue(roles.values().stream().flatMap(role -> role.getPermissions().stream())
                .noneMatch(p -> p.getPermissionName().equals(permission.name())));
    }
}
