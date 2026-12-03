package com.md.admin.iam.api.feign;

import com.md.admin.common.core.api.R;
import com.md.admin.iam.api.dto.PlatformPermissionDTO;
import com.md.admin.iam.api.dto.UserInfoDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "md-iam", contextId = "iamUserClient")
public interface IamUserClient {

    @GetMapping("/api/auth/inner/user-info")
    R<UserInfoDTO> getUserInfo(@RequestParam("userId") Long userId);

    @GetMapping("/api/auth/inner/platform-permission")
    R<PlatformPermissionDTO> checkPlatformPermission(@RequestParam("userId") Long userId,
                                                    @RequestParam("platformCode") String platformCode);
}
