package example;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import it.ness.queryable.annotations.QRs;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;

@Entity
@QRs("/native-routes")
public class NativeRoute extends PanacheEntityBase {
    @Id @GeneratedValue public Long id;
    public String name;
}
