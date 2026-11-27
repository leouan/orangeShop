package store.orchard;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@Profile("demo & !prod")
class DemoDatabase {
    @Bean(destroyMethod = "close")
    EmbeddedPostgres embeddedPostgres(@Value("${shop.demo-db}") String directory,
                                     @Value("${server.address}") String bindAddress) throws IOException {
        if (!java.net.InetAddress.getByName(bindAddress).isLoopbackAddress()) {
            throw new IllegalStateException("The demo server must bind to a loopback address");
        }
        var builder = EmbeddedPostgres.builder();
        if (!directory.isBlank()) {
            builder.setDataDirectory(Path.of(directory).toAbsolutePath()).setCleanDataDirectory(false);
        }
        return builder.start();
    }

    @Bean
    DataSource dataSource(EmbeddedPostgres postgres) {
        return postgres.getPostgresDatabase();
    }

    @Bean
    ApplicationRunner demoCatalog(JdbcTemplate db) {
        return args -> db.update("""
                UPDATE product SET subtitle = '清甜多汁 · 果园风味',
                    description = ?, contact = ?,
                    privacy = '这是本地演示。请使用虚构姓名、手机号和地址进行验收。'
                WHERE id = 1 AND subtitle = ''
                """, """
                来自江西省龙南市的正宗赣南脐橙，切开就能闻到橙香，果肉细嫩，咬一口满是清甜的橙汁。

                收到后请及时开箱检查。如有坏果，请拍照联系店家。完好的橙子放在阴凉通风处，避免阳光直晒。
                """.stripTrailing(), "店主：小蔡\n联系电话：18664304084（微信同号）");
    }
}
