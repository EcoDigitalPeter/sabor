package com.ottimizo.users;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ottimizo.common.audit.AuditService;
import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import com.ottimizo.common.security.Role;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class UserRegistrationServiceTest {

    @Mock
    private AppUserRepository users;
    @Mock
    private AuditService auditService;

    private UserRegistrationService service;

    @BeforeEach
    void setUp() {
        service = new UserRegistrationService(users, auditService);
    }

    @Test
    void registerFromJwt_createsLocalUser_whenAbsent() {
        UUID authUserId = UUID.randomUUID();
        AppUser created = user(30L, authUserId, "Cliente Novo", "cliente@example.com");
        when(users.findByAuthUserId(authUserId)).thenReturn(Optional.empty(), Optional.of(created));
        when(users.insertClienteIfAuthUserIdAbsent(authUserId, "Cliente Novo", "cliente@example.com", Role.CLIENTE.name()))
            .thenReturn(1);

        RegistrationResult result = service.registerFromJwt(jwt(authUserId, "cliente@example.com"), new RegisterRequest("Cliente Novo"));

        assertThat(result.created()).isTrue();
        assertThat(result.user().id()).isEqualTo(30L);
        verify(auditService).record(eq((Long) null), eq("UTILIZADOR_REGISTADO"), eq("user"), eq(30L), anyMap());
    }

    @Test
    void registerFromJwt_fetchesExistingUser_whenConcurrentInsertWins() {
        UUID authUserId = UUID.randomUUID();
        AppUser existing = user(31L, authUserId, "Cliente Existente", "cliente@example.com");
        when(users.findByAuthUserId(authUserId)).thenReturn(Optional.empty(), Optional.of(existing));
        when(users.insertClienteIfAuthUserIdAbsent(authUserId, "Cliente Novo", "cliente@example.com", Role.CLIENTE.name()))
            .thenReturn(0);

        RegistrationResult result = service.registerFromJwt(jwt(authUserId, "cliente@example.com"), new RegisterRequest("Cliente Novo"));

        assertThat(result.created()).isFalse();
        assertThat(result.user().id()).isEqualTo(31L);
        verify(auditService, never()).record(eq((Long) null), eq("UTILIZADOR_REGISTADO"), eq("user"), eq(31L), anyMap());
    }

    @Test
    void registerFromJwt_translatesEmailConflict_withoutQueryingAfterFailedInsert() {
        UUID authUserId = UUID.randomUUID();
        when(users.findByAuthUserId(authUserId)).thenReturn(Optional.empty());
        when(users.insertClienteIfAuthUserIdAbsent(authUserId, "Cliente Novo", "cliente@example.com", Role.CLIENTE.name()))
            .thenThrow(new DataIntegrityViolationException("ux_users_email"));

        assertThatThrownBy(() -> service.registerFromJwt(jwt(authUserId, "cliente@example.com"), new RegisterRequest("Cliente Novo")))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA006_DUPLICATE);

        verify(users, times(1)).findByAuthUserId(authUserId);
        verifyNoInteractions(auditService);
    }

    @Test
    void registerFromJwt_rejectsInvalidSubject() {
        Jwt jwt = Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject("not-a-uuid")
            .claim("email", "cliente@example.com")
            .build();

        assertThatThrownBy(() -> service.registerFromJwt(jwt, new RegisterRequest("Cliente")))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA001_VALIDATION);
    }

    private Jwt jwt(UUID authUserId, String email) {
        return Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(authUserId.toString())
            .claim("email", email)
            .build();
    }

    private AppUser user(Long id, UUID authUserId, String name, String email) {
        AppUser user = new AppUser(authUserId, name, email, Role.CLIENTE);
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
