import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.File;
import javax.imageio.ImageIO;

class ReadPairing {
    public static void main(String[] args) throws Exception {
        var image = ImageIO.read(new File(args[0]));
        int w = image.getWidth(), h = image.getHeight();
        var pixels = image.getRGB(0, 0, w, h, null, 0, w);
        var source = new RGBLuminanceSource(w, h, pixels);
        var data = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)));
        System.out.write(data.getText().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
