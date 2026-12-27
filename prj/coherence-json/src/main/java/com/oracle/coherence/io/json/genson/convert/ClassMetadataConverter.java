/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates.
 *
 * Copyright 2011-2014 Genson - Cepoi Eugen
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use
 * this file except in compliance with the License.
 *
 * Unless required by applicable law or agreed to in writing, software distributed
 * under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */

package com.oracle.coherence.io.json.genson.convert;


import com.oracle.coherence.common.base.Logger;
import com.oracle.coherence.io.json.genson.Context;
import com.oracle.coherence.io.json.genson.Converter;
import com.oracle.coherence.io.json.genson.Genson;
import com.oracle.coherence.io.json.genson.JsonBindingException;
import com.oracle.coherence.io.json.genson.Wrapper;
import com.oracle.coherence.io.json.genson.annotation.HandleClassMetadata;
import com.oracle.coherence.io.json.genson.reflect.TypeUtil;
import com.oracle.coherence.io.json.genson.stream.ObjectReader;
import com.oracle.coherence.io.json.genson.stream.ObjectWriter;
import com.oracle.coherence.io.json.genson.stream.ValueType;
import com.oracle.coherence.io.json.internal.SerializationGate;
import java.lang.reflect.Type;
import java.util.Collection;
import jakarta.json.JsonValue;

/**
 * Converter responsible of writing and reading @class metadata. This is useful if you want to be
 * able to deserialize all serialized objects without knowing their concrete type. Metadata is
 * written only in objects (never in arrays or literals) and is always the first element in the
 * object. Most default converters are annotated with @HandleClassMetada indicating that they will
 * not have class metadata written nor use it during deserialization. This feature is disabled by
 * default, to enable it use {@link com.oracle.coherence.io.json.genson.GensonBuilder#useClassMetadata(boolean)}.
 * Genson provides also a aliases mechanism that will replace the class name with the value of your alias
 * in the generated stream. You should use it as it is more "secure" and provides you more flexibility.
 * Indeed if you change the name or package of your class you will still be able to deserialize to it.
 * An example allowing to serialize a object and then deserialize it back without knowing its type would be:
 * <p/>
 * <pre>
 * class Foo {
 * }
 *
 * Genson genson = new GensonBuilder().useClassMetadata(true).addAlias("foo", Foo.class).create();
 * String json = genson.serialize(new Foo());
 * // json value will be {&quot;@class&quot;:&quot;Foo&quot;}
 * Foo foo = (Foo) genson.deserialize(json, Object.class);
 * </pre>
 *
 * @param <T>
 * @author Eugen Cepoi
* @see com.oracle.coherence.io.json.genson.stream.ObjectWriter#writeMetadata(String, String) ObjectWriter.metadata(key, value)
 * @see com.oracle.coherence.io.json.genson.stream.ObjectReader#metadata(String) ObjectReader.metadata("class")
 * @see com.oracle.coherence.io.json.genson.Genson#aliasFor(Class) Genson.aliasFor(Class)
 */
public class ClassMetadataConverter<T> extends Wrapper<Converter<T>> implements Converter<T> {
  public static class ClassMetadataConverterFactory extends ChainedFactory {
    private final boolean classMetadataWithStaticType;

    public ClassMetadataConverterFactory(boolean classMetadataWithStaticType) {
      this.classMetadataWithStaticType = classMetadataWithStaticType;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Override
    protected Converter<?> create(Type type, Genson genson, Converter<?> nextConverter) {
      if (nextConverter == null)
        throw new IllegalArgumentException(
          "nextConverter must be not null for ClassMetadataConverter, "
            + "as ClassMetadataConverter can not be the last converter in the chain!");

      Class<?> rawClass = TypeUtil.getRawClass(type);
      if (genson.isWithClassMetadata()
            && !Wrapper.toAnnotatedElement(nextConverter).isAnnotationPresent(HandleClassMetadata.class))
        return new ClassMetadataConverter(rawClass, nextConverter, classMetadataWithStaticType);
      else
        return nextConverter;
    }
  }

  private final boolean classMetadataWithStaticType;
  private final Class<T> tClass;

  public ClassMetadataConverter(Class<T> tClass, Converter<T> delegate, boolean classMetadataWithStaticType) {
    super(delegate);
    this.tClass = tClass;
    this.classMetadataWithStaticType = classMetadataWithStaticType;
  }

  public void serialize(T obj, ObjectWriter writer, Context ctx) throws Exception {
    // When the declared type is Object, omit metadata for a collection only if its
    // runtime converter handles metadata itself. This lets the ordinary CollectionConverter
    // write a JSON array for POF collection views while preserving alias enforcement for
    // custom collection converters that do not declare @HandleClassMetadata.
    boolean fCollectionHandlesMetadata = obj instanceof Collection && Object.class.equals(tClass) &&
        Wrapper.toAnnotatedElement(ctx.genson.provideConverter(obj.getClass()))
              .isAnnotationPresent(HandleClassMetadata.class);
    if (obj != null && !fCollectionHandlesMetadata && !isDefaultObjectType(obj, ctx) &&
        !isJsonValue(obj.getClass()) &&
        (classMetadataWithStaticType || !tClass.equals(obj.getClass()))) {
          writer.beginNextObjectMetadata()
                  .writeMetadata("class", ctx.genson.aliasFor(obj.getClass()));
    }

    wrapped.serialize(obj, writer, ctx);
  }

  public T deserialize(ObjectReader reader, Context ctx) throws Exception {
    if (ValueType.OBJECT.equals(reader.getValueType()) && !isJsonValue(tClass)) {
      int depth = SerializationGate.enterJsonClassMetadata();
      try {
        String className = reader.nextObjectMetadata().metadata("class");
        if (className != null) {
          try {
            Class<?> classFromMetadata = ctx.genson.classForJsonClassMetadata(className);

            if (!SerializationGate.isValidClassMetadata(className, classFromMetadata, tClass, depth)) {
              throw new JsonBindingException("Unable to de-serialize " + classFromMetadata.getName());
            }

            if (!classFromMetadata.equals(tClass)) {
              Converter<T> deser = ctx.genson.provideConverter(classFromMetadata);
              return deser.deserialize(reader, ctx);
            }
          } catch (ClassNotFoundException e) {
            Logger.warn("Unable to resolve JSON @class metadata class: " + boundedMetadataValue(className));
            throw new JsonBindingException(
              "Could not use @class metadata, no such class: " + className, e);
          }
        }
        return wrapped.deserialize(reader, ctx);
      } finally {
        SerializationGate.exitJsonClassMetadata();
      }
    }
    return wrapped.deserialize(reader, ctx);
  }

  private boolean isDefaultObjectType(T obj, Context ctx) {
    return obj.getClass().equals(ctx.genson.defaultClass(ValueType.OBJECT));
  }

  private boolean isJsonValue(Class<?> clazz) {
    return JsonValue.class.isAssignableFrom(clazz);
  }

  private static String boundedMetadataValue(String value) {
    if (value == null) {
      return "";
    }

    String clean = value.replaceAll("[^\\p{Print}]", "?");
    return clean.length() <= 160 ? clean : clean.substring(0, 160);
  }
}
