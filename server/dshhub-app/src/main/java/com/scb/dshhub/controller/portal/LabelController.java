package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.SkillLabelDto;
import com.scb.dshhub.service.PublicLabelAppService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开标签查询控制器。
 */
@RestController
@RequestMapping({"/api/v1/labels", "/api/web/labels"})
public class LabelController extends BaseApiController {

    private final PublicLabelAppService publicLabelAppService;

    /**
     * 创建公开标签查询控制器。
     */
    public LabelController(PublicLabelAppService publicLabelAppService,
                           ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.publicLabelAppService = publicLabelAppService;
    }

    /**
     * 列出可见标签。
     */
    @GetMapping
    public ApiResponse<List<SkillLabelDto>> listVisibleLabels() {
        return ok("response.success.read", publicLabelAppService.listVisibleFilters());
    }
}
