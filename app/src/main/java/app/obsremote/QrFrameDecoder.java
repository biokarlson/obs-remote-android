package app.obsremote;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.nio.ByteBuffer;

final class QrFrameDecoder {
    private final QRCodeReader reader = new QRCodeReader();
    private byte[] luminance;

    String decode(ByteBuffer plane, int width, int height, int rowStride, int pixelStride) {
        int start = plane.position();
        if (width <= 0 || height <= 0 || pixelStride <= 0
                || (long) width * height > 16_000_000L
                || rowStride < (long) (width - 1) * pixelStride + 1
                || (long) (height - 1) * rowStride + (long) (width - 1) * pixelStride
                        >= plane.remaining()) {
            return null;
        }
        if (luminance == null || luminance.length != width * height) {
            luminance = new byte[width * height];
        }
        ByteBuffer bytes = plane.duplicate();
        for (int row = 0; row < height; row++) {
            int offset = start + row * rowStride;
            if (pixelStride == 1) {
                bytes.position(offset);
                bytes.get(luminance, row * width, width);
            } else {
                for (int column = 0; column < width; column++) {
                    luminance[row * width + column] = bytes.get(offset + column * pixelStride);
                }
            }
        }
        var source = new PlanarYUVLuminanceSource(luminance, width, height, 0, 0,
                width, height, false);
        try {
            return reader.decode(new BinaryBitmap(new HybridBinarizer(source))).getText();
        } catch (ReaderException e) {
            return null;
        }
    }
}
