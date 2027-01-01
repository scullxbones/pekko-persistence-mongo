package pekko.contrib.persistence.mongodb

import com.typesafe.config.{Config, ConfigFactory}
import org.apache.pekko.actor.{ActorSystem, ExtendedActorSystem}
import org.apache.pekko.persistence.query.Offset
import org.apache.pekko.serialization.{Serialization, SerializationExtension, Serializer}

import java.nio.charset.StandardCharsets.UTF_8

object SerializedPayloadSpec {
  case class Bound(value: String)
  /** Not a case class: those are Serializable, which is bound to Java serialization by default */
  class Unbound(val value: String)

  val SerializerId = 987654

  /** Needs the class as type hint, but does not write a string manifest */
  class HintedSerializer extends Serializer {
    override def identifier: Int = SerializerId
    override def includeManifest: Boolean = true

    override def toBinary(o: AnyRef): Array[Byte] = o match {
      case Bound(value) => value.getBytes(UTF_8)
      case u: Unbound => u.value.getBytes(UTF_8)
      case other => throw new IllegalArgumentException(s"Unexpected $other")
    }

    override def fromBinary(bytes: Array[Byte], manifest: Option[Class[_]]): AnyRef = {
      val value = new String(bytes, UTF_8)
      manifest match {
        case Some(c) if c == classOf[Bound] => Bound(value)
        case Some(c) if c == classOf[Unbound] => new Unbound(value)
        case None => value
        case other => throw new IllegalArgumentException(s"Unexpected $other")
      }
    }
  }
}

class SerializedPayloadSpec extends BaseUnitTest {
  import SerializedPayloadSpec._

  private val config: Config = ConfigFactory.parseString(
    s"""
       |pekko.actor {
       |  allow-java-serialization = off
       |  serializers.hinted = "${classOf[HintedSerializer].getName}"
       |  serialization-bindings {
       |    "${classOf[Bound].getName}" = hinted
       |  }
       |}
       |""".stripMargin).withFallback(ConfigFactory.load())

  private def withSerialization[T](testCode: (Serialization, LoadClass) => T): T =
    ConfigLoanFixture.withConfig(config, "unused", "serialized-payload") { case (system: ActorSystem, _) =>
      testCode(SerializationExtension(system), system.asInstanceOf[ExtendedActorSystem].dynamicAccess)
    }

  private def read(className: String)(implicit ser: Serialization, loadClass: LoadClass): AnyRef =
    Serialized[AnyRef]("foo".getBytes(UTF_8), className, Set.empty, Some(SerializerId), None).content

  "A serialized payload without manifest" should "be read with the serializer bound to its class" in withSerialization { (s, l) =>
    implicit val ser: Serialization = s
    implicit val loadClass: LoadClass = l
    read(classOf[Bound].getName) shouldBe Bound("foo")
  }

  it should "round trip" in withSerialization { (s, l) =>
    implicit val ser: Serialization = s
    implicit val loadClass: LoadClass = l
    val serialized = Serialized(Bound("bar"), Set.empty[String])
    serialized.serializedManifest shouldBe None
    serialized.content shouldBe Bound("bar")
  }

  it should "pass the class to the write-time serializer when the class has no binding" in withSerialization { (s, l) =>
    implicit val ser: Serialization = s
    implicit val loadClass: LoadClass = l
    read(classOf[Unbound].getName) match {
      case u: Unbound => u.value shouldBe "foo"
      case other => fail(s"Unexpected $other")
    }
  }

  it should "use the write-time serializer without type hint when the class does not exist" in withSerialization { (s, l) =>
    implicit val ser: Serialization = s
    implicit val loadClass: LoadClass = l
    read("does.not.Exist") shouldBe "foo"
  }

  "An event" should "be converted to an envelope" in {
    val envelope = Event("pid", 3L, StringPayload("foo", Set.empty)).toEnvelope(Offset.sequence(7L))
    envelope.offset shouldBe Offset.sequence(7L)
    envelope.persistenceId shouldBe "pid"
    envelope.sequenceNr shouldBe 3L
    envelope.event shouldBe "foo"
    envelope.timestamp shouldBe 0L
  }
}
