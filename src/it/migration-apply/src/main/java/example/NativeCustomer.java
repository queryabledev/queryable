package example;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import it.ness.queryable.annotations.Q;
import it.ness.queryable.annotations.QRs;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Column;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

@Entity
@QRs("/native-customers")
@FilterDef(name = "NativeCustomer.obj.name", parameters = @ParamDef(name = "name", type = String.class))
@Filter(name = "NativeCustomer.obj.name", condition = "name = :name")
public class NativeCustomer extends PanacheEntityBase {
    @Id @GeneratedValue public Long id;
    @Q @Column(nullable = false, unique = true) public String name;
}
