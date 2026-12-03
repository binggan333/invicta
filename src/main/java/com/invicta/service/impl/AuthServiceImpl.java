package com.invicta.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.invicta.client.LegacyApiClient;
import com.invicta.common.AccountUnavailableException;
import com.invicta.common.EmailAlreadyRegisteredException;
import com.invicta.common.EmailDeliveryException;
import com.invicta.common.ExistingAccountRequiredException;
import com.invicta.common.ExistingAccountUnavailableException;
import com.invicta.common.InvalidCredentialsException;
import com.invicta.common.TooManyCodeRequestsException;
import com.invicta.common.VerificationCodeInvalidException;
import com.invicta.config.InvictaProperties;
import com.invicta.entity.SysOrganEntity;
import com.invicta.mapper.SysOrganMapper;
import com.invicta.model.AuthModels;
import com.invicta.model.EmailCodePurpose;
import com.invicta.model.OrganizationAccount;
import com.invicta.model.OrganizationProfileRequest;
import com.invicta.model.LegacyApiResponse;
import com.invicta.model.RegistrationRequest;
import com.invicta.service.AuthService;
import com.invicta.service.EmailCodeSender;
import com.invicta.service.EmailCodeStore;
import com.invicta.service.TokenService;
import com.invicta.util.EmailAddressUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class AuthServiceImpl implements AuthService {
    private static final Logger log = LoggerFactory.getLogger(AuthServiceImpl.class);
    private final SysOrganMapper organizationMapper;
    private final EmailCodeStore codes;
    private final EmailCodeSender sender;
    private final TokenService tokens;
    private final InvictaProperties properties;
    private final LegacyApiClient legacy;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom random = new SecureRandom();

    public AuthServiceImpl(SysOrganMapper organizationMapper, EmailCodeStore codes, EmailCodeSender sender,
                           TokenService tokens, InvictaProperties properties, LegacyApiClient legacy,
                           PasswordEncoder passwordEncoder) {
        this.organizationMapper = organizationMapper;
        this.codes = codes;
        this.sender = sender;
        this.tokens = tokens;
        this.properties = properties;
        this.legacy = legacy;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public AuthModels.EmailCheckResponse checkEmail(String email) {
        String normalizedEmail = EmailAddressUtils.normalize(email);
        if (existsByEmail(normalizedEmail)) {
            return new AuthModels.EmailCheckResponse(true, AuthModels.EmailStatus.REGISTERED);
        }
        if (existsByLegacyEmail(normalizedEmail)) {
            return new AuthModels.EmailCheckResponse(true, AuthModels.EmailStatus.EXISTING_ACCOUNT);
        }
        return new AuthModels.EmailCheckResponse(false, AuthModels.EmailStatus.AVAILABLE);
    }

    @Override
    public void requestCode(String email, EmailCodePurpose purpose) {
        String normalizedEmail = EmailAddressUtils.normalize(email);
        validatePurpose(normalizedEmail, purpose);

        issueCode(normalizedEmail, normalizedEmail, purpose);
        log.info("邮箱验证码已发送 email={} purpose={}", EmailAddressUtils.mask(normalizedEmail), purpose);
    }

    @Override
    public void requestExistingAccountCode(String orgName) {
        SysOrganEntity organization = findExistingAccount(orgName);
        String email = existingEmail(organization);
        issueCode(existingIdentity(organization, email), email, EmailCodePurpose.LOGIN);
        log.info("已有商户验证码已发送 orgId={} email={}",
                organization.getOrgId(), EmailAddressUtils.mask(email));
    }

    private void issueCode(String identity, String recipient, EmailCodePurpose purpose) {

        String code = "%06d".formatted(random.nextInt(1_000_000));
        boolean issued = codes.issue(identity, purpose, code,
                properties.auth().codeTtl(), properties.auth().codeCooldown());
        if (!issued) {
            throw new TooManyCodeRequestsException();
        }
        try {
            sender.send(recipient, code);
        } catch (RuntimeException exception) {
            codes.invalidate(identity, purpose);
            throw new EmailDeliveryException(exception);
        }
    }

    @Override
    public TokenService.TokenResponse verify(String email, String code) {
        String normalizedEmail = EmailAddressUtils.normalize(email);
        OrganizationAccount account = findActiveByEmail(normalizedEmail)
                .map(this::toAccount)
                .orElseThrow(AccountUnavailableException::new);
        if (!codes.consume(normalizedEmail, EmailCodePurpose.LOGIN, code)) {
            throw new VerificationCodeInvalidException();
        }
        log.info("邮箱验证码登录成功 orgId={}", account.orgId());
        return tokens.issue(account);
    }

    @Override
    public TokenService.TokenResponse verifyExistingAccount(String orgName, String code) {
        SysOrganEntity organization = findExistingAccount(orgName);
        String email = existingEmail(organization);
        if (!codes.consume(existingIdentity(organization, email), EmailCodePurpose.LOGIN, code)) {
            throw new VerificationCodeInvalidException();
        }
        log.info("已有商户验证码登录成功 orgId={}", organization.getOrgId());
        return tokens.issue(toExistingAccount(organization, email));
    }

    @Override
    public TokenService.TokenResponse loginWithPassword(String email, String password) {
        String normalizedEmail = EmailAddressUtils.normalize(email);
        SysOrganEntity organization = findActiveByEmail(normalizedEmail)
                .orElseThrow(InvalidCredentialsException::new);
        if (organization.getPasswordHash() == null
                || !passwordEncoder.matches(password, organization.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        log.info("密码登录成功 orgId={}", organization.getOrgId());
        return tokens.issue(toAccount(organization));
    }

    @Override
    public TokenService.TokenResponse register(RegistrationRequest request) {
        String email = EmailAddressUtils.normalize(request.email());
        validatePassword(request.password());
        if (existsByEmail(email)) {
            throw new EmailAlreadyRegisteredException();
        }
        if (existsByLegacyEmail(email)) {
            throw new ExistingAccountRequiredException();
        }
        if (!codes.consume(email, EmailCodePurpose.REGISTRATION, request.code())) {
            throw new VerificationCodeInvalidException();
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", request.password());
        legacy.postSigned("/api/invicta/account/register", body, Object.class);
        SysOrganEntity organization = findActiveByEmail(email).orElseThrow(AccountUnavailableException::new);
        createPrepaidRechargeAddress(organization.getOrgId());
        log.info("Invicta账号注册成功 orgId={} email={}",
                organization.getOrgId(), EmailAddressUtils.mask(email));
        return tokens.issue(toAccount(organization));
    }

    @Override
    public TokenService.TokenResponse completeProfile(long orgId, OrganizationProfileRequest request) {
        log.info("开始完善商户资料 orgId={} orgType={}", orgId, request.orgType());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orgId", orgId);
        body.put("orgName", request.orgName().trim());
        body.put("orgType", request.orgType());
        LegacyApiResponse response = legacy.postSigned("/api/invicta/organization/profile",
                body, LegacyApiResponse.class);
        if (response == null || !Integer.valueOf(200).equals(response.code())) {
            log.error("UTC Pay 商户资料提交失败 orgId={} orgType={} legacyCode={} legacyMessage={} legacyDescription={}",
                    orgId, request.orgType(), response == null ? null : response.code(),
                    response == null ? null : safeDiagnostic(response.msg()),
                    response == null ? null : safeDiagnostic(response.description()));
            if (response != null && response.msg() != null
                    && response.msg().contains("请先向预付费账户充值")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "error.prepaid.deposit-required");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "error.request-failed");
        }

        SysOrganEntity organization = findActiveById(orgId).orElseThrow(AccountUnavailableException::new);
        log.info("商户资料完善成功 orgId={} orgType={}", orgId, request.orgType());
        return tokens.issue(toAccount(organization));
    }

    /** 外部错误摘要限制长度并去掉换行，避免日志注入；不记录响应 data。 */
    private String safeDiagnostic(String value) {
        if (value == null) return null;
        String clean = value.replace('\r', ' ').replace('\n', ' ');
        return clean.substring(0, Math.min(clean.length(), 1000));
    }

    private void validatePurpose(String email, EmailCodePurpose purpose) {
        if (purpose == EmailCodePurpose.LOGIN && findActiveByEmail(email).isEmpty()) {
            throw new AccountUnavailableException();
        }
        if (purpose == EmailCodePurpose.REGISTRATION && existsByEmail(email)) {
            throw new EmailAlreadyRegisteredException();
        }
        if (purpose == EmailCodePurpose.REGISTRATION && existsByLegacyEmail(email)) {
            throw new ExistingAccountRequiredException();
        }
    }

    private Optional<SysOrganEntity> findActiveByEmail(String email) {
        LambdaQueryWrapper<SysOrganEntity> query = availableLoginAccountQuery();
        query.eq(SysOrganEntity::getEmail, email);
        List<SysOrganEntity> organizations = organizationMapper.selectList(query);
        return organizations.stream().findFirst();
    }

    private Optional<SysOrganEntity> findActiveById(long orgId) {
        LambdaQueryWrapper<SysOrganEntity> query = availableLoginAccountQuery();
        query.eq(SysOrganEntity::getOrgId, orgId);
        return Optional.ofNullable(organizationMapper.selectOne(query));
    }

    private SysOrganEntity findExistingAccount(String orgName) {
        LambdaQueryWrapper<SysOrganEntity> query = Wrappers.lambdaQuery();
        query.eq(SysOrganEntity::getOrgName, orgName.trim());
        query.isNull(SysOrganEntity::getEmail);
        query.eq(SysOrganEntity::getOrgState, 0);
        notDeleted(query);
        List<SysOrganEntity> organizations = organizationMapper.selectList(query);
        if (organizations.size() != 1) {
            throw new ExistingAccountUnavailableException();
        }
        return organizations.get(0);
    }

    private LambdaQueryWrapper<SysOrganEntity> availableLoginAccountQuery() {
        LambdaQueryWrapper<SysOrganEntity> query = Wrappers.lambdaQuery();
        query.and(item -> item.eq(SysOrganEntity::getOrgState, 0)
                .or(pending -> pending.eq(SysOrganEntity::getOrgState, 1)
                        .isNotNull(SysOrganEntity::getPasswordHash)));
        notDeleted(query);
        return query;
    }

    private void notDeleted(LambdaQueryWrapper<SysOrganEntity> query) {
        query.and(item -> item.eq(SysOrganEntity::getIsDelete, false)
                .or().isNull(SysOrganEntity::getIsDelete));
    }

    private boolean existsByEmail(String email) {
        LambdaQueryWrapper<SysOrganEntity> query = Wrappers.lambdaQuery();
        query.eq(SysOrganEntity::getEmail, email);
        return organizationMapper.selectCount(query) > 0;
    }

    private boolean existsByLegacyEmail(String email) {
        LambdaQueryWrapper<SysOrganEntity> query = Wrappers.lambdaQuery();
        query.eq(SysOrganEntity::getOrgEmail, email);
        query.isNull(SysOrganEntity::getEmail);
        notDeleted(query);
        return organizationMapper.selectCount(query) > 0;
    }

    private String existingEmail(SysOrganEntity organization) {
        if (organization.getOrgEmail() == null || organization.getOrgEmail().isBlank()) {
            throw new ExistingAccountUnavailableException();
        }
        return EmailAddressUtils.normalize(organization.getOrgEmail());
    }

    private String existingIdentity(SysOrganEntity organization, String email) {
        return "existing:" + organization.getOrgId() + ':' + email;
    }

    /**
     * 注册完成后调用 UTC Pay 原有创建逻辑。开户失败不回滚已创建的登录账号，用户可通过预付费接口重试。
     */
    private void createPrepaidRechargeAddress(long orgId) {
        try {
            legacy.postSigned("/api/invicta/prepaid/rechargeAddress/create",
                    Map.of("orgId", orgId), Object.class);
            log.info("注册后预付费充值账户创建完成 orgId={}", orgId);
        } catch (RuntimeException exception) {
            log.error("注册后预付费充值账户创建失败，等待用户重试 orgId={}", orgId, exception);
        }
    }

    private OrganizationAccount toAccount(SysOrganEntity organization) {
        int orgType = organization.getOrgType() == null ? -1 : organization.getOrgType();
        boolean profileCompleted = Boolean.TRUE.equals(organization.getProfileCompleted());
        String name = profileCompleted ? organization.getOrgName() : organization.getEmail();
        return new OrganizationAccount(organization.getOrgId(), name, organization.getEmail(), orgType,
                profileCompleted, Set.of(roleFor(orgType, profileCompleted)));
    }

    private OrganizationAccount toExistingAccount(SysOrganEntity organization, String email) {
        int orgType = organization.getOrgType() == null ? -1 : organization.getOrgType();
        return new OrganizationAccount(organization.getOrgId(), organization.getOrgName(), email, orgType,
                true, Set.of(roleFor(orgType, true)));
    }

    private String roleFor(int orgType, boolean profileCompleted) {
        if (!profileCompleted) {
            return "onboarding";
        }
        return switch (orgType) {
            case 0 -> "operator";
            case 1, 2 -> "agent";
            case 3 -> "proMerchant";
            case 4 -> "liteMerchant";
            case 5 -> "stdMerchant";
            default -> "organization";
        };
    }

    private void validatePassword(String password) {
        int bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < 8 || bytes > 72) {
            throw new IllegalArgumentException("密码长度必须为 8 至 72 个 UTF-8 字节");
        }
    }
}
