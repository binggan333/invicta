package com.invicta.model;

import io.swagger.v3.oas.annotations.media.Schema;

/** 商户合约发布状态。 */
public final class ContractModels {
    private ContractModels() {
    }

    @Schema(description = "商户在一条链上的合约发布状态")
    public record DeployStatus(
            @Schema(description = "链 ID") Integer chainId,
            @Schema(description = "状态：1 待发布、3 已提交待链上确认、0 已启用、2 已禁用") Integer status,
            @Schema(description = "冷多签合约地址；发布前可能为空") String multiSigColdAddr,
            @Schema(description = "热多签合约地址；轻量版或发布前可能为空") String multiSigHotAddr) {
    }
}
