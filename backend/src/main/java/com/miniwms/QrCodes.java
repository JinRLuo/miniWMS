package com.miniwms;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.EncodeHintType;
import com.google.zxing.ReaderException;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import javax.imageio.ImageIO;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class QrCodes {
    @Cacheable(cacheNames = "qr-images", key = "#link")
    public byte[] png(String link) throws Exception {
        return png(new QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 320, 320));
    }

    record Label(String link, byte[] png) {}

    static boolean isWechatLink(String link) {
        return link != null && link.length() <= 512 && link.matches("https?://(?:[a-zA-Z0-9-]+\\.)*weixin\\.qq\\.com/[!-~]+");
    }

    // Keep the exact WeChat payload, but print whole modules without a logo or caption.
    Label wechatLabel(byte[] original) {
        try {
            var image = ImageIO.read(new ByteArrayInputStream(original));
            if (image == null) throw new IOException();
            var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
            String link = decodeLink(bitmap);
            if (!isWechatLink(link)) throw new IOException();
            var hints = Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.H, EncodeHintType.MARGIN, 4);
            var writer = new QRCodeWriter();
            int size = writer.encode(link, BarcodeFormat.QR_CODE, 0, 0, hints).getWidth() * 12;
            return new Label(link, png(writer.encode(link, BarcodeFormat.QR_CODE, size, size, hints)));
        } catch (ReaderException | WriterException | IOException | IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法识别微信返回的库位二维码，请稍后重试");
        }
    }

    private static String decodeLink(BinaryBitmap bitmap) throws ReaderException {
        var reader = new QRCodeReader();
        try {
            return reader.decode(bitmap, Map.of(DecodeHintType.TRY_HARDER, true)).getText();
        } catch (ReaderException detectionFailed) {
            // Some module patterns confuse the finder detector. WeChat puts the caption below the square.
            int side = Math.min(bitmap.getWidth(), bitmap.getHeight());
            var square = bitmap.crop(0, 0, side, side);
            return reader.decode(square, Map.of(DecodeHintType.PURE_BARCODE, true)).getText();
        }
    }

    private static byte[] png(BitMatrix matrix) throws IOException {
        var stream = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(matrix, "PNG", stream);
        return stream.toByteArray();
    }
}
