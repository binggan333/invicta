package com.invicta.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.invicta.entity.OrgContractWalletEntity;
import com.invicta.mapper.OrgContractWalletMapper;
import com.invicta.model.ContractModels;
import com.invicta.service.ContractService;
import org.springframework.stereotype.Service;

import java.util.List;

/** 直接读取共用数据库中的链钱包状态。 */
@Service
public class ContractServiceImpl implements ContractService {
    private final OrgContractWalletMapper mapper;

    public ContractServiceImpl(OrgContractWalletMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<ContractModels.DeployStatus> status(long orgId) {
        return mapper.selectList(Wrappers.<OrgContractWalletEntity>lambdaQuery()
                        .eq(OrgContractWalletEntity::getOrgId, orgId)
                        .eq(OrgContractWalletEntity::getIsDelete, 0)
                        .orderByAsc(OrgContractWalletEntity::getChainId))
                .stream().map(wallet -> new ContractModels.DeployStatus(wallet.getChainId(),
                        wallet.getStatus(), wallet.getMultiSigColdAddr(), wallet.getMultiSigHotAddr()))
                .toList();
    }
}
