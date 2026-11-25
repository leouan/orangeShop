package store.orchard;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class RegionDirectory {
    record Province(String name, List<City> cities) {}

    record City(String name, List<String> districts) {}

    private final List<Province> provinces;

    RegionDirectory(ObjectMapper mapper) throws IOException {
        try (var regions = new ClassPathResource("regions/mainland.json").getInputStream()) {
            provinces = List.copyOf(mapper.readValue(regions, new TypeReference<List<Province>>() {}));
        }
    }

    List<Province> provinces() {
        return provinces;
    }

    boolean contains(String province, String city, String district) {
        return provinces.stream().filter(item -> item.name().equals(province))
                .flatMap(item -> item.cities().stream()).anyMatch(item ->
                        item.name().equals(city) && item.districts().contains(district));
    }
}
