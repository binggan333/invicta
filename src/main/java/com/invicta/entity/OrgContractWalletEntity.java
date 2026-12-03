package com.invicta.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 各链商户合约发布状态，仅用于读取。 */
@Data
@TableName("sys_org_chain_wallet")
public class OrgContractWalletEntity {
    @TableId
    private Long id;
    private Long orgId;
    private Integer chainId;
    private Integer status;
    private String multiSigColdAddr;
    private String multiSigHotAddr;
    private Integer isDelete;
}
