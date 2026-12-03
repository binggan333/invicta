package com.invicta.controller;

import com.invicta.model.ContractModels;
import com.invicta.security.CurrentUser;
import com.invicta.service.ContractService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 商户合约发布进度。 */
@Tag(name = "商户合约", description = "按链查询商户合约自动发布进度")
@RestController
@RequestMapping("/api/v1/contract")
public class ContractController {
    private final ContractService service;

    public ContractController(ContractService service) {
        this.service = service;
    }

    @Operation(summary = "查询各链合约发布状态")
    @GetMapping("/deploy/status")
    public List<ContractModels.DeployStatus> status(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "目标商户 ID；仅超管可指定其他商户")
            @RequestParam(required = false) Long orgId) {
        CurrentUser user = CurrentUser.from(jwt);
        return service.status(user.requestedReadOrgId(orgId));
    }
}
