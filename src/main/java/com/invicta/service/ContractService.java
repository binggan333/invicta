package com.invicta.service;

import com.invicta.model.ContractModels;
import java.util.List;

/** 查询各链合约发布状态。 */
public interface ContractService {
    List<ContractModels.DeployStatus> status(long orgId);
}
