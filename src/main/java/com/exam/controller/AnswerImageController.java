package com.exam.controller;

import com.exam.auth.JwtUser;
import com.exam.common.result.Result;
import com.exam.mapper.AnswerImageMapper;
import com.exam.service.AnswerImageService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/exams/records/{recordId}")
public class AnswerImageController {

    private final AnswerImageService images;

    public AnswerImageController(AnswerImageService images) {
        this.images = images;
    }

    @PostMapping(path = "/questions/{questionId}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('STUDENT')")
    public Result<List<Long>> upload(@PathVariable Long recordId, @PathVariable Long questionId,
                                     @RequestParam("image") MultipartFile file, @AuthenticationPrincipal JwtUser user) {
        return Result.success(images.upload(recordId, questionId, user.getId(), file));
    }

    @DeleteMapping("/questions/{questionId}/images/{imageId}")
    @PreAuthorize("hasRole('STUDENT')")
    public Result<List<Long>> delete(@PathVariable Long recordId, @PathVariable Long questionId,
                                     @PathVariable Long imageId, @AuthenticationPrincipal JwtUser user) {
        return Result.success(images.delete(recordId, questionId, imageId, user.getId()));
    }

    @GetMapping("/images/{imageId}")
    public ResponseEntity<byte[]> get(@PathVariable Long recordId, @PathVariable Long imageId,
                                       @AuthenticationPrincipal JwtUser user) {
        AnswerImageMapper.Content content = images.get(recordId, imageId, user);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.getContentType()))
                .cacheControl(CacheControl.noStore())
                .body(content.getImageData());
    }
}
