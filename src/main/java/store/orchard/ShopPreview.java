package store.orchard;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@Profile("demo & !prod")
class ShopPreview {
    @GetMapping({"/", "/shop"})
    String shop() {
        return "shop";
    }
}
