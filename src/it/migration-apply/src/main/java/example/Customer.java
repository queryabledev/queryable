package example;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import it.ness.queryable.annotations.Q;
import it.ness.queryable.annotations.QRs;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;
import java.time.LocalDate;

@Entity
@QRs("/customers")
@FilterDef(name = "Customer.obj.name", parameters = @ParamDef(name = "name", type = String.class))
@Filter(name = "Customer.obj.name", condition = "name = :name")
@FilterDef(name = "Customer.obj.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
@Filter(name = "Customer.obj.created", condition = "created = :created")
@FilterDef(name = "Customer.from.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
@Filter(name = "Customer.from.created", condition = "created >= :created")
@FilterDef(name = "Customer.to.created", parameters = @ParamDef(name = "created", type = LocalDate.class))
@Filter(name = "Customer.to.created", condition = "created <= :created")
public class Customer extends PanacheEntityBase {
    @Id @GeneratedValue public Long id;
    @Q public String name;
    @Q public LocalDate created;
}
