package example;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import it.ness.queryable.annotations.QLike;
import it.ness.queryable.annotations.QList;
import it.ness.queryable.annotations.QRs;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

@Entity
@QRs("/owned-widgets")
@FilterDef(name = "OwnedWidget.owner.visible", parameters = @ParamDef(name = "owner", type = String.class))
@Filter(name = "OwnedWidget.owner.visible", condition = "owner = :owner OR owner = 'ALL'")
@FilterDef(name = "OwnedWidget.obj.ids", parameters = @ParamDef(name = "ids", type = String.class))
@Filter(name = "OwnedWidget.obj.ids", condition = "uuid IN (:ids)")
@FilterDef(name = "OwnedWidget.obj.uuids", parameters = @ParamDef(name = "uuids", type = String.class))
@Filter(name = "OwnedWidget.obj.uuids", condition = "uuid IN (:uuids)")
@FilterDef(name = "OwnedWidget.like.title", parameters = @ParamDef(name = "title", type = String.class))
@Filter(name = "OwnedWidget.like.title", condition = "lower(title) LIKE :title")
public class OwnedWidget extends PanacheEntityBase {
    @Id @QList public String uuid;
    @QLike public String title;
    public String owner;
}
