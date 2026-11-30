package ru.trafficmarkering.controller;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.file.PresignUploadRequestDTO;
import ru.trafficmarkering.service.storage.FileStorage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FileControllerTest {

    private final FileStorage fileStorage = mock(FileStorage.class);
    private final FileController controller = new FileController(fileStorage);

    private static PresignUploadRequestDTO request(String filename, String type) {
        return PresignUploadRequestDTO.builder().filename(filename).contentType(type).build();
    }

    @Test
    void scriptableMaterialsAreRejectedWhateverTheSpelling() {
        for (String type : new String[]{"text/html; charset=utf-8", "TEXT/HTML;charset=utf-8", "application/xml", "text/xml",
                "image/svg+xml;charset=utf-8", "application/xhtml+xml", "text/javascript", "application/vnd.foo+xml",
                "text/plain, text/html", "application/x-unknown", "font/svg+xml", "application/x-font-svg"}) {
            assertThatThrownBy(() -> controller.presignCampaignMaterial(request("brief.html", type)))
                    .as(type).isInstanceOf(ResponseStatusException.class);
        }
        verify(fileStorage, never()).presignUpload(anyString(), anyString(), anyString());
    }

    @Test
    void materialIsSignedWithCheckedTypeWithoutParameters() {
        when(fileStorage.presignUpload(any(), any(), any())).thenReturn(new FileStorage.PresignedUpload("https://s/put", "k"));

        controller.presignCampaignMaterial(request("brief.pdf", "application/pdf; charset=binary"));
        verify(fileStorage).presignUpload("brief.pdf", "application/pdf", FileController.CAMPAIGN_MATERIAL_PREFIX);

        for (String type : new String[]{"application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/zip", "image/png", "video/mp4", "audio/mpeg", "application/octet-stream", "text/plain",
                // как их шлют Safari и Linux, плюс шрифты брендов
                "text/rtf", "application/x-gzip", "application/x-compressed-tar", "application/x-compressed",
                "application/x-rar", "application/json", "application/epub+zip",
                "font/ttf", "font/otf", "font/woff2", "application/x-font-ttf", "application/font-woff"}) {
            assertThat(FileController.allowedMaterial(type)).as(type).isTrue();
        }
    }

    @Test
    void proofTypesAreComparedWithoutParameters() {
        when(fileStorage.presignUpload(any(), any(), any())).thenReturn(new FileStorage.PresignedUpload("https://s/put", "k"));

        controller.presignPlacementProof(request("shot.png", "Image/PNG"));
        verify(fileStorage).presignUpload(eq("shot.png"), eq("image/png"), eq(FileController.PLACEMENT_PROOF_PREFIX));
        assertThatThrownBy(() -> controller.presignCampaignPhoto(request("a.svg", "image/svg+xml")))
                .isInstanceOf(ResponseStatusException.class);
    }
}
